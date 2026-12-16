package com.safetics.reports;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import com.safetics.core.audit.AuditService;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;
import com.safetics.reports.ReportCatalogDtos.ConsumableItemRequest;
import com.safetics.reports.ReportCatalogDtos.ConsumableItemView;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Позиції витрат (коронка, розширювач, ПММ, буровий розчин…). Пізніше — спільна номенклатура зі складом. */
@Service
public class ConsumableItemService {

    private static final TypeReference<Map<String, String>> NAME = new TypeReference<>() {
    };
    private static final String SELECT =
            """
            select i.id, i.code, i.name, i.unit, i.serial_tracked, i.fuel, i.template_key, i.archived_at,
                   coalesce((select array_agg(c.activity_code_id order by ac.code)
                             from consumable_item_code c join activity_code ac on ac.id = c.activity_code_id
                             where c.item_id = i.id), '{}') as activity_code_ids
            from consumable_item i
            """;

    private final JdbcClient db;
    private final JsonMapper json;
    private final AuditService audit;

    public ConsumableItemService(JdbcClient db, JsonMapper json, AuditService audit) {
        this.db = db;
        this.json = json;
        this.audit = audit;
    }

    public List<ConsumableItemView> list(boolean includeArchived) {
        return db.sql(SELECT + (includeArchived ? "" : " where i.archived_at is null") + " order by i.code")
                .query(this::map).list();
    }

    public ConsumableItemView get(UUID id) {
        return db.sql(SELECT + " where i.id = ?").param(id).query(this::map).optional().orElseThrow(ApiException::notFound);
    }

    public Optional<ConsumableItemView> findByCode(String code) {
        return db.sql(SELECT + " where i.code = ?").param(code).query(this::map).optional();
    }

    public ConsumableItemView create(ConsumableItemRequest request, String templateKey) {
        validate(request);
        if (findByCode(request.code()).isPresent()) {
            throw ApiException.validation("code", "duplicate");
        }
        UUID id = db.sql("""
                        insert into consumable_item (company_id, code, name, unit, serial_tracked, fuel, template_key)
                        values (?, ?, cast(? as jsonb), ?, ?, ?, ?)
                        returning id
                        """)
                .params(TenantContext.requireCompanyId(), request.code(), json.writeValueAsString(request.name()),
                        request.unit().trim(), Boolean.TRUE.equals(request.serialTracked()), Boolean.TRUE.equals(request.fuel()),
                        templateKey)
                .query(UUID.class).single();
        if (request.activityCodeIds() != null) {
            saveCodes(id, request.activityCodeIds());
        }
        audit.record("consumable_item", id, "create", Map.of("code", request.code()));
        return get(id);
    }

    public ConsumableItemView update(UUID id, ConsumableItemRequest request) {
        ConsumableItemView existing = get(id);
        if (!existing.code().equals(request.code())) {
            throw ApiException.validation("code", "immutable");
        }
        validate(request);
        db.sql("""
                        update consumable_item set name = cast(? as jsonb), unit = ?, serial_tracked = ?,
                                                   fuel = coalesce(?, fuel), updated_at = now()
                        where id = ?
                        """)
                .params(json.writeValueAsString(request.name()), request.unit().trim(),
                        Boolean.TRUE.equals(request.serialTracked()), request.fuel(), id)
                .update();
        if (request.activityCodeIds() != null) {
            saveCodes(id, request.activityCodeIds());
        }
        audit.record("consumable_item", id, "update", Map.of("code", request.code()));
        return get(id);
    }

    public ConsumableItemView setArchived(UUID id, boolean archived) {
        ConsumableItemView existing = get(id);
        if (existing.archived() == archived) {
            return existing;
        }
        db.sql("update consumable_item set archived_at = " + (archived ? "now()" : "null") + ", updated_at = now() where id = ?")
                .param(id).update();
        audit.record("consumable_item", id, archived ? "archive" : "restore", Map.of("code", existing.code()));
        return get(id);
    }

    // ---------------------------------------------------------------- імпорт з Excel / CSV

    private static final List<String> YES = List.of("так", "yes", "true", "1", "да", "sim");
    private static final List<String> NO = List.of("ні", "no", "false", "0", "нет", "não", "nao", "");

    /** Шаблон імпорту: наявні позиції (для масового редагування), «Серійний облік» — список так / ні. */
    public com.safetics.core.export.TableExport.File template(String lang, String format) {
        boolean uk = !"en".equals(lang);
        List<String> header = uk
                ? List.of("Код", "Назва", "Одиниця", "Коди операцій", "Серійний облік", "Паливо")
                : List.of("Code", "Name", "Unit", "Activity codes", "Serial tracked", "Fuel");
        Map<UUID, String> codeById = activityCodes().entrySet().stream()
                .collect(java.util.stream.Collectors.toMap(Map.Entry::getValue, Map.Entry::getKey, (a, b) -> a));
        List<List<Object>> rows = new java.util.ArrayList<>();
        for (ConsumableItemView item : list(false)) {
            rows.add(List.of(item.code(), localized(item.name(), lang), item.unit(),
                    String.join(", ", item.activityCodeIds().stream().map(id -> codeById.getOrDefault(id, "")).toList()),
                    item.serialTracked() ? (uk ? "так" : "yes") : (uk ? "ні" : "no"),
                    item.fuel() ? (uk ? "так" : "yes") : (uk ? "ні" : "no")));
        }
        com.safetics.core.export.TableExport.Table table = new com.safetics.core.export.TableExport.Table(header, rows);
        String name = "safetics-consumable-items";
        if ("csv".equals(format)) {
            return com.safetics.core.export.TableExport.file(table, "csv", name, name);
        }
        return new com.safetics.core.export.TableExport.File(name + ".xlsx", com.safetics.core.export.TableExport.XLSX,
                com.safetics.core.export.TableExport.xlsx(table, uk ? "Позиції" : "Items", List.of(
                        new com.safetics.core.export.TableExport.Validation(4, uk ? List.of("так", "ні") : List.of("yes", "no")),
                        new com.safetics.core.export.TableExport.Validation(5, uk ? List.of("так", "ні") : List.of("yes", "no")))));
    }

    /**
     * Імпорт за кодом: нового коду — створення, наявного — назва (мовою lang), одиниця, коди операцій, серійний
     * облік. Нічого не видаляється. dryRun — лише перевірка; інакше записуються рядки без помилок.
     */
    @org.springframework.transaction.annotation.Transactional
    public com.safetics.core.export.ImportDtos.ImportResult importItems(com.safetics.core.export.TableImport.Sheet sheet,
                                                                         String lang, boolean dryRun) {
        int codeCol = sheet.column("Код", "Code");
        int nameCol = sheet.column("Назва", "Name");
        int unitCol = sheet.column("Одиниця", "Unit");
        int codesCol = sheet.column("Коди операцій", "Activity codes");
        int serialCol = sheet.column("Серійний облік", "Serial tracked");
        int fuelCol = sheet.column("Паливо", "Fuel");
        if (codeCol < 0 || nameCol < 0 || unitCol < 0) {
            throw ApiException.validation("file", "missing_columns");
        }
        Map<String, UUID> codes = activityCodes();
        Map<String, ConsumableItemView> existing = new java.util.HashMap<>();
        for (ConsumableItemView item : list(true)) {
            existing.put(item.code(), item);
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        List<com.safetics.core.export.ImportDtos.ImportRow> result = new java.util.ArrayList<>();
        int created = 0;
        int updated = 0;
        int unchanged = 0;
        int failed = 0;
        for (int i = 0; i < sheet.rows().size(); i++) {
            List<String> row = sheet.rows().get(i);
            int rowNumber = i + 2;
            Map<String, String> errors = new LinkedHashMap<>();
            String detail = null;
            String code = com.safetics.core.export.TableImport.Sheet.cell(row, codeCol).toLowerCase(java.util.Locale.ROOT);
            String name = com.safetics.core.export.TableImport.Sheet.cell(row, nameCol);
            String unit = com.safetics.core.export.TableImport.Sheet.cell(row, unitCol);
            if (code.isEmpty()) {
                errors.put("code", "required");
            } else if (!code.matches("[a-z0-9][a-z0-9_.-]{0,49}")) {
                errors.put("code", "invalid_format");
            } else if (!seen.add(code)) {
                errors.put("code", "duplicate");
            }
            if (name.isEmpty()) {
                errors.put("name", "required");
            }
            if (unit.isEmpty()) {
                errors.put("unit", "required");
            } else if (unit.length() > 20) {
                errors.put("unit", "too_long");
            }
            List<UUID> codeIds = new java.util.ArrayList<>();
            for (String part : com.safetics.core.export.TableImport.Sheet.cell(row, codesCol).split("[,;]")) {
                String key = part.trim().toUpperCase(java.util.Locale.ROOT);
                if (key.isEmpty()) {
                    continue;
                }
                UUID id = codes.get(key);
                if (id == null) {
                    errors.put("activityCodes", "not_found");
                    detail = part.trim();
                } else if (!codeIds.contains(id)) {
                    codeIds.add(id);
                }
            }
            String serialText = com.safetics.core.export.TableImport.Sheet.cell(row, serialCol).toLowerCase(java.util.Locale.ROOT);
            Boolean serial = YES.contains(serialText) ? Boolean.TRUE : NO.contains(serialText) ? Boolean.FALSE : null;
            if (serial == null) {
                errors.put("serialTracked", "invalid_option");
            }
            // Без колонки «Паливо» (старий шаблон) — без змін
            Boolean fuel = null;
            if (fuelCol >= 0) {
                String fuelText = com.safetics.core.export.TableImport.Sheet.cell(row, fuelCol).toLowerCase(java.util.Locale.ROOT);
                fuel = YES.contains(fuelText) ? Boolean.TRUE : NO.contains(fuelText) ? Boolean.FALSE : null;
                if (fuel == null) {
                    errors.put("fuel", "invalid_option");
                }
            }
            if (!errors.isEmpty()) {
                failed++;
                result.add(new com.safetics.core.export.ImportDtos.ImportRow(rowNumber, code, "error", errors, detail));
                continue;
            }
            ConsumableItemView current = existing.get(code);
            String action;
            if (current == null) {
                action = "create";
                created++;
                if (!dryRun) {
                    create(new ConsumableItemRequest(code, Map.of(lang, name), unit, serial, codeIds, fuel), null);
                }
            } else {
                boolean same = name.equals(current.name().get(lang)) && unit.equals(current.unit())
                        && serial == current.serialTracked() && (fuel == null || fuel == current.fuel())
                        && new java.util.HashSet<>(codeIds).equals(new java.util.HashSet<>(current.activityCodeIds()));
                if (same) {
                    action = "unchanged";
                    unchanged++;
                } else {
                    action = "update";
                    updated++;
                    if (!dryRun) {
                        Map<String, String> names = new LinkedHashMap<>(current.name());
                        names.put(lang, name);
                        update(current.id(), new ConsumableItemRequest(code, names, unit, serial, codeIds, fuel));
                    }
                }
            }
            result.add(new com.safetics.core.export.ImportDtos.ImportRow(rowNumber, code, action, Map.of(), null));
        }
        return new com.safetics.core.export.ImportDtos.ImportResult(result, created, updated, unchanged, failed, !dryRun);
    }

    /** Коди операцій компанії (активні): код у верхньому регістрі → id. */
    private Map<String, UUID> activityCodes() {
        Map<String, UUID> result = new LinkedHashMap<>();
        db.sql("select id, code from activity_code where archived_at is null order by code")
                .query((rs, n) -> Map.entry(rs.getString("code").toUpperCase(java.util.Locale.ROOT), rs.getObject("id", UUID.class)))
                .list().forEach(e -> result.putIfAbsent(e.getKey(), e.getValue()));
        return result;
    }

    private static String localized(Map<String, String> name, String lang) {
        String value = name.get(lang);
        if (value != null && !value.isBlank()) {
            return value;
        }
        return name.values().stream().filter(v -> v != null && !v.isBlank()).findFirst().orElse("");
    }

    private void saveCodes(UUID id, List<UUID> codeIds) {
        List<UUID> unique = codeIds.stream().distinct().toList();
        for (UUID codeId : unique) {
            if (!Boolean.TRUE.equals(db.sql("select exists (select 1 from activity_code where id = ?)").param(codeId)
                    .query(Boolean.class).single())) {
                throw ApiException.validation("activityCodeIds", "not_found");
            }
        }
        db.sql("delete from consumable_item_code where item_id = ?").param(id).update();
        for (UUID codeId : unique) {
            db.sql("insert into consumable_item_code (company_id, item_id, activity_code_id) values (?, ?, ?)")
                    .params(TenantContext.requireCompanyId(), id, codeId).update();
        }
    }

    private static void validate(ConsumableItemRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (!request.code().matches("[a-z0-9][a-z0-9_.-]{0,49}")) {
            errors.put("code", "invalid_format");
        }
        if (request.name().isEmpty() || request.name().values().stream().allMatch(v -> v == null || v.isBlank())) {
            errors.put("name", "required");
        }
        if (request.unit().trim().length() > 20) {
            errors.put("unit", "too_long");
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
    }

    private ConsumableItemView map(ResultSet rs, int rowNum) throws SQLException {
        return new ConsumableItemView(
                rs.getObject("id", UUID.class),
                rs.getString("code"),
                json.readValue(rs.getString("name"), NAME),
                rs.getString("unit"),
                rs.getBoolean("serial_tracked"),
                rs.getBoolean("fuel"),
                rs.getString("template_key"),
                rs.getObject("archived_at") != null,
                List.of((UUID[]) rs.getArray("activity_code_ids").getArray()));
    }
}
