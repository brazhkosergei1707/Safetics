package com.safetics.reports;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import com.safetics.assets.AssetTypeService;
import com.safetics.assets.FieldDefinition;
import com.safetics.core.audit.AuditService;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;
import com.safetics.items.ItemTypeService;
import com.safetics.reports.ReportCatalogDtos.ActivityCodeRequest;
import com.safetics.reports.ReportCatalogDtos.ActivityCodeView;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Коди операцій журналу часу: один перелік на компанію (шаблон галузі + власні коди). Код, що вже
 * використано, не видаляється — лише архівується.
 */
@Service
public class ActivityCodeService {

    static final Set<String> CATEGORIES = Set.of("productive", "contractor_npt", "client_standby", "other");
    static final Set<String> VOLUME_KINDS = Set.of("none", "interval", "quantity", "items");

    /** Поля рядка інтервального коду за замовчуванням (буріння): типорозмір і керн. */
    public static final List<FieldDefinition> DRILLING_FIELDS = List.of(
            new FieldDefinition("coreSize", Map.of("en", "Core size", "uk", "Типорозмір", "pt", "Diâmetro"), "string",
                    null, null, null, null, null),
            new FieldDefinition("coreLength", Map.of("en", "Core length", "uk", "Керн", "pt", "Testemunho"), "number",
                    "m", null, BigDecimal.ZERO, null, null));

    private static final TypeReference<List<FieldDefinition>> FIELDS = new TypeReference<>() {
    };

    private static final TypeReference<Map<String, String>> NAME = new TypeReference<>() {
    };
    private static final String SELECT =
            "select id, code, name, category, billable, volume_kind, unit, line_fields, item_type_id, item_status, sort_order,"
                    + " template_key, archived_at"
                    + " from activity_code";

    private final JdbcClient db;
    private final JsonMapper json;
    private final AuditService audit;
    private final ItemTypeService itemTypes;

    public ActivityCodeService(JdbcClient db, JsonMapper json, AuditService audit, ItemTypeService itemTypes) {
        this.itemTypes = itemTypes;
        this.db = db;
        this.json = json;
        this.audit = audit;
    }

    public List<ActivityCodeView> list(boolean includeArchived) {
        return db.sql(SELECT + (includeArchived ? "" : " where archived_at is null") + " order by sort_order, code")
                .query(this::map).list();
    }

    /** Коди проєкту (у порядку довідника компанії), зокрема архівні, якщо їх не прибрали з проєкту. */
    public List<ActivityCodeView> listForProject(UUID projectId) {
        return db.sql(SELECT + " where id in (select activity_code_id from project_activity_code where project_id = ?)"
                        + " order by sort_order, code")
                .param(projectId).query(this::map).list();
    }

    /** Додати коди в проєкт (наявні пропускаються); архівний чи чужий код — помилка. */
    @org.springframework.transaction.annotation.Transactional
    public void addToProject(UUID projectId, List<UUID> codeIds) {
        for (UUID codeId : codeIds) {
            ActivityCodeView code = db.sql(SELECT + " where id = ?").param(codeId).query(this::map).optional()
                    .orElseThrow(() -> ApiException.validation("codeIds", "not_found"));
            if (code.archived()) {
                throw ApiException.validation("codeIds", "archived");
            }
            db.sql("""
                            insert into project_activity_code (company_id, project_id, activity_code_id, created_by)
                            values (?, ?, ?, ?)
                            on conflict do nothing
                            """)
                    .params(TenantContext.requireCompanyId(), projectId, codeId,
                            TenantContext.current().map(TenantContext.Tenant::userId).orElse(null))
                    .update();
        }
        audit.record("project", projectId, "activity_codes_add", Map.of("codes", codeIds.size()));
    }

    /** Прибрати код з проєкту: у нових рядках рапортів його не буде, збережені рядки лишаються. */
    public void removeFromProject(UUID projectId, UUID codeId) {
        int removed = db.sql("delete from project_activity_code where project_id = ? and activity_code_id = ?")
                .params(projectId, codeId).update();
        if (removed > 0) {
            audit.record("project", projectId, "activity_codes_remove", Map.of("codeId", codeId));
        }
    }

    public ActivityCodeView get(UUID id) {
        return db.sql(SELECT + " where id = ?").param(id).query(this::map).optional().orElseThrow(ApiException::notFound);
    }

    public Optional<ActivityCodeView> findByCode(String code) {
        return db.sql(SELECT + " where code = ?").param(code).query(this::map).optional();
    }

    public ActivityCodeView create(ActivityCodeRequest request, String templateKey) {
        String kind = volumeKind(request, "none");
        String unit = unit(kind, request.unit());
        List<FieldDefinition> fields = request.lineFields() != null ? request.lineFields()
                : "interval".equals(kind) ? DRILLING_FIELDS : List.of();
        validate(request, kind, unit, fields);
        validateItems(kind, request.itemTypeId(), request.itemStatus());
        if (findByCode(request.code()).isPresent()) {
            throw ApiException.validation("code", "duplicate");
        }
        UUID id = db.sql("""
                        insert into activity_code (company_id, code, name, category, billable, volume_kind, unit, line_fields,
                                                   item_type_id, item_status, sort_order, template_key)
                        values (?, ?, cast(? as jsonb), ?, ?, ?, ?, cast(? as jsonb), ?, ?, ?, ?)
                        returning id
                        """)
                .params(TenantContext.requireCompanyId(), request.code(), json.writeValueAsString(request.name()),
                        request.category(), billable(request), kind, unit, json.writeValueAsString(fields),
                        itemType(kind, request.itemTypeId()), itemStatus(kind, request.itemStatus()),
                        request.sortOrder() == null ? 0 : request.sortOrder(),
                        templateKey)
                .query(UUID.class).single();
        audit.record("activity_code", id, "create", Map.of("code", request.code()));
        return get(id);
    }

    public ActivityCodeView update(UUID id, ActivityCodeRequest request) {
        ActivityCodeView existing = get(id);
        if (!existing.code().equals(request.code())) {
            throw ApiException.validation("code", "immutable");
        }
        String kind = volumeKind(request, existing.volumeKind());
        String unit = unit(kind, request.unit() != null || !kind.equals(existing.volumeKind()) ? request.unit() : existing.unit());
        List<FieldDefinition> fields = request.lineFields() != null ? request.lineFields()
                : kind.equals(existing.volumeKind()) ? existing.lineFields()
                : "interval".equals(kind) ? DRILLING_FIELDS : List.of();
        validate(request, kind, unit, fields);
        validateItems(kind, request.itemTypeId(), request.itemStatus());
        // Код у рапортах: вид обсягу й розмірність не змінюються (збережені обсяги — у базовій одиниці)
        boolean changesMeaning = !kind.equals(existing.volumeKind())
                || (unit != null && existing.unit() != null && !Units.sameDimension(unit, existing.unit()));
        if (changesMeaning && db.sql("select exists (select 1 from shift_report_time where activity_code_id = ?)")
                .param(id).query(Boolean.class).single()) {
            throw ApiException.validation("volumeKind", "in_use");
        }
        db.sql("""
                        update activity_code set name = cast(? as jsonb), category = ?, billable = ?, volume_kind = ?, unit = ?,
                                                 line_fields = cast(? as jsonb), item_type_id = ?, item_status = ?,
                                                 sort_order = ?, updated_at = now()
                        where id = ?
                        """)
                .params(json.writeValueAsString(request.name()), request.category(), billable(request), kind, unit,
                        json.writeValueAsString(fields), itemType(kind, request.itemTypeId()),
                        itemStatus(kind, request.itemStatus()),
                        request.sortOrder() == null ? existing.sortOrder() : request.sortOrder(), id)
                .update();
        audit.record("activity_code", id, "update", Map.of("code", request.code()));
        return get(id);
    }

    public ActivityCodeView setArchived(UUID id, boolean archived) {
        ActivityCodeView existing = get(id);
        if (existing.archived() == archived) {
            return existing;
        }
        db.sql("update activity_code set archived_at = " + (archived ? "now()" : "null") + ", updated_at = now() where id = ?")
                .param(id).update();
        audit.record("activity_code", id, archived ? "archive" : "restore", Map.of("code", existing.code()));
        return get(id);
    }

    /** Продуктивний час і простій з вини замовника оплачуються, решта — ні. */
    static boolean defaultBillable(String category) {
        return "productive".equals(category) || "client_standby".equals(category);
    }

    private static boolean billable(ActivityCodeRequest request) {
        return request.billable() != null ? request.billable() : defaultBillable(request.category());
    }

    /** Вид обсягу із запиту: volumeKind, або drilling = true → interval (старий формат), або поточний. */
    private static String volumeKind(ActivityCodeRequest request, String current) {
        if (request.volumeKind() != null && !request.volumeKind().isBlank()) {
            return request.volumeKind();
        }
        if (request.drilling() != null) {
            return request.drilling() ? "interval" : ("interval".equals(current) ? "none" : current);
        }
        return current;
    }

    /** Обсяг «з реєстру елементів»: тип елементів обов'язковий, статус — зі статусів типу. */
    private void validateItems(String kind, UUID itemTypeId, String itemStatus) {
        if (!"items".equals(kind)) {
            return;
        }
        if (itemTypeId == null) {
            throw ApiException.validation("itemTypeId", "required");
        }
        var type = itemTypes.find(itemTypeId).orElseThrow(() -> ApiException.validation("itemTypeId", "not_found"));
        if (itemStatus != null && !itemStatus.isBlank()
                && type.statuses().stream().noneMatch(s -> s.code().equals(itemStatus))) {
            throw ApiException.validation("itemStatus", "invalid_option");
        }
    }

    private static UUID itemType(String kind, UUID itemTypeId) {
        return "items".equals(kind) ? itemTypeId : null;
    }

    private static String itemStatus(String kind, String itemStatus) {
        return "items".equals(kind) && itemStatus != null && !itemStatus.isBlank() ? itemStatus : null;
    }

    /** Інтервал — завжди метри; елементи — штуки; без обсягу — без одиниці. */
    private static String unit(String kind, String unit) {
        if ("none".equals(kind)) {
            return null;
        }
        if ("interval".equals(kind)) {
            return "m";
        }
        if ("items".equals(kind)) {
            return "pcs";
        }
        return unit == null || unit.isBlank() ? null : unit;
    }

    private static void validate(ActivityCodeRequest request, String kind, String unit, List<FieldDefinition> fields) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (!VOLUME_KINDS.contains(kind)) {
            errors.put("volumeKind", "invalid_option");
        } else if (!"none".equals(kind)) {
            if (unit == null) {
                errors.put("unit", "required");
            } else if (!Units.CODE_UNITS.contains(unit)) {
                errors.put("unit", "invalid_option");
            }
        }
        AssetTypeService.validateFields(fields, errors, "lineFields");
        if (!request.code().matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,29}")) {
            errors.put("code", "invalid_format");
        }
        if (request.name().isEmpty() || request.name().values().stream().allMatch(v -> v == null || v.isBlank())) {
            errors.put("name", "required");
        }
        if (!CATEGORIES.contains(request.category())) {
            errors.put("category", "invalid_option");
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
    }

    private ActivityCodeView map(ResultSet rs, int rowNum) throws SQLException {
        return new ActivityCodeView(
                rs.getObject("id", UUID.class),
                rs.getString("code"),
                json.readValue(rs.getString("name"), NAME),
                rs.getString("category"),
                rs.getBoolean("billable"),
                "interval".equals(rs.getString("volume_kind")),
                rs.getString("volume_kind"),
                rs.getString("unit"),
                json.readValue(rs.getString("line_fields"), FIELDS),
                rs.getObject("item_type_id", UUID.class),
                rs.getString("item_status"),
                rs.getInt("sort_order"),
                rs.getString("template_key"),
                rs.getObject("archived_at") != null);
    }
}
