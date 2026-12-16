package com.safetics.warehouse;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.safetics.core.audit.AuditService;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;
import com.safetics.warehouse.WarehouseDtos.BalanceView;
import com.safetics.warehouse.WarehouseDtos.InventoryRequest;
import com.safetics.warehouse.WarehouseDtos.InventoryResult;
import com.safetics.warehouse.WarehouseDtos.MovementView;
import com.safetics.warehouse.WarehouseDtos.ReceiptLine;
import com.safetics.warehouse.WarehouseDtos.ReceiptRequest;
import com.safetics.warehouse.WarehouseDtos.WarehouseRequest;
import com.safetics.warehouse.WarehouseDtos.WarehouseView;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Склад: центральний склад компанії (створюється при першому зверненні) і склади проєктів. Залишок — сума рухів
 * позиції на складі; рухи не змінюються. Витрати рапорту списуються, поки рапорт подано (подано / виправлено
 * замовником / перевірено), витрати задачі — коли задача виконана; інакше — сторно (рух з протилежним знаком).
 * Склад списання: прив'язаний до обладнання (бурова зміни / обладнання задачі) склад проєкту → основний склад
 * проєкту → центральний. Склади проєктів видно на видимих проєктах (RLS проєкту).
 */
@Service
public class StockService {

    private static final TypeReference<Map<String, String>> NAMES = new TypeReference<>() {
    };
    private static final List<String> POSTED_REPORT = List.of("submitted", "corrected", "accepted");

    private static final String WAREHOUSE_SELECT = """
            select w.id, w.name, w.project_id, p.code as project_code, w.asset_id, a.code as asset_code, w.central,
                   w.is_default, w.archived_at
            from warehouse w
                     left join project p on p.id = w.project_id
                     left join asset a on a.id = w.asset_id
            where (w.project_id is null or p.id is not null)
            """;

    private final JdbcClient db;
    private final JsonMapper json;
    private final AuditService audit;
    private final ForecastService forecast;

    public StockService(JdbcClient db, JsonMapper json, AuditService audit, ForecastService forecast) {
        this.db = db;
        this.json = json;
        this.audit = audit;
        this.forecast = forecast;
    }

    // ---------------------------------------------------------------- склади

    public List<WarehouseView> warehouses(boolean includeArchived, UUID projectId) {
        central();
        StringBuilder sql = new StringBuilder(WAREHOUSE_SELECT);
        List<Object> params = new ArrayList<>();
        if (!includeArchived) {
            sql.append(" and w.archived_at is null");
        }
        if (projectId != null) {
            sql.append(" and w.project_id = ?");
            params.add(projectId);
        }
        sql.append(" order by w.central desc, p.code nulls first, w.name");
        return db.sql(sql.toString()).params(params).query(this::mapWarehouse).list();
    }

    public WarehouseView warehouse(UUID id) {
        return db.sql(WAREHOUSE_SELECT + " and w.id = ?").param(id).query(this::mapWarehouse).optional()
                .orElseThrow(ApiException::notFound);
    }

    @Transactional
    public WarehouseView create(WarehouseRequest request) {
        if (request.projectId() == null) {
            throw ApiException.validation("projectId", "required");
        }
        checkProject(request.projectId());
        checkAsset(request.projectId(), request.assetId());
        boolean isDefault = Boolean.TRUE.equals(request.isDefault()) || !Boolean.TRUE.equals(db.sql(
                        "select exists (select 1 from warehouse where project_id = ? and is_default and archived_at is null)")
                .param(request.projectId()).query(Boolean.class).single());
        if (isDefault) {
            clearDefault(request.projectId());
        }
        UUID id = db.sql("""
                        insert into warehouse (company_id, name, project_id, asset_id, is_default)
                        values (?, ?, ?, ?, ?) returning id
                        """)
                .params(TenantContext.requireCompanyId(), request.name().trim(), request.projectId(), request.assetId(), isDefault)
                .query(UUID.class).single();
        audit.record("warehouse", id, "create", Map.of("name", request.name().trim(), "projectId", request.projectId()));
        return warehouse(id);
    }

    @Transactional
    public WarehouseView update(UUID id, WarehouseRequest request) {
        WarehouseView existing = warehouse(id);
        if (existing.central()) {
            db.sql("update warehouse set name = ?, updated_at = now() where id = ?").params(request.name().trim(), id).update();
        } else {
            checkProject(existing.projectId());
            checkAsset(existing.projectId(), request.assetId());
            boolean isDefault = Boolean.TRUE.equals(request.isDefault());
            if (isDefault && !existing.isDefault()) {
                clearDefault(existing.projectId());
            }
            db.sql("update warehouse set name = ?, asset_id = ?, is_default = ?, updated_at = now() where id = ?")
                    .params(request.name().trim(), request.assetId(), isDefault, id).update();
        }
        audit.record("warehouse", id, "update", Map.of("name", request.name().trim()));
        return warehouse(id);
    }

    /** В архів — лише порожній склад (без залишків); центральний — ніколи. */
    @Transactional
    public WarehouseView setArchived(UUID id, boolean archived) {
        WarehouseView existing = warehouse(id);
        if (existing.central()) {
            throw ApiException.conflict("warehouse_central");
        }
        if (archived && Boolean.TRUE.equals(db.sql("""
                        select exists (select 1 from stock_movement where warehouse_id = ?
                                       group by item_id having sum(quantity) <> 0)
                        """).param(id).query(Boolean.class).single())) {
            throw ApiException.conflict("warehouse_not_empty");
        }
        db.sql("update warehouse set archived_at = " + (archived ? "now()" : "null")
                + ", is_default = " + (archived ? "false" : "is_default") + ", updated_at = now() where id = ?").param(id).update();
        audit.record("warehouse", id, archived ? "archive" : "restore", Map.of("name", existing.name()));
        return warehouse(id);
    }

    // ---------------------------------------------------------------- залишки й рухи

    public List<BalanceView> balances(UUID warehouseId, UUID projectId, UUID itemId) {
        central();
        StringBuilder sql = new StringBuilder("""
                select w.id as warehouse_id, w.name as warehouse_name, w.central, p.code as project_code,
                       i.id as item_id, i.code as item_code, i.name as item_name, i.unit, sum(m.quantity) as quantity,
                       sum(m.transit) as in_transit
                from (select warehouse_id, item_id, quantity, 0 as transit from stock_movement
                      union all
                      select t.to_warehouse_id, l.item_id, 0, l.quantity
                      from stock_transfer t join stock_transfer_line l on l.transfer_id = t.id
                      where t.status = 'sent') m
                         join warehouse w on w.id = m.warehouse_id
                         left join project p on p.id = w.project_id
                         join consumable_item i on i.id = m.item_id
                where (w.project_id is null or p.id is not null)
                """);
        List<Object> params = new ArrayList<>();
        filters(sql, params, warehouseId, projectId, itemId);
        sql.append("""
                 group by w.id, w.name, w.central, p.code, i.id, i.code, i.name, i.unit
                 having sum(m.quantity) <> 0 or sum(m.transit) <> 0
                 order by w.central desc, p.code nulls first, w.name, i.code
                """);
        return db.sql(sql.toString()).params(params)
                .query((rs, n) -> new BalanceView(rs.getObject("warehouse_id", UUID.class), rs.getString("warehouse_name"),
                        rs.getBoolean("central"), rs.getString("project_code"), rs.getObject("item_id", UUID.class),
                        rs.getString("item_code"), json.readValue(rs.getString("item_name"), NAMES), rs.getString("unit"),
                        rs.getBigDecimal("quantity"), rs.getBigDecimal("in_transit")))
                .list();
    }

    /** Рухи за період (за замовчуванням — усі), новіші першими; до 2000. */
    public List<MovementView> movements(UUID warehouseId, UUID projectId, UUID itemId, LocalDate from, LocalDate to) {
        StringBuilder sql = new StringBuilder("""
                select m.id, m.happened_on, m.kind, w.id as warehouse_id, w.name as warehouse_name,
                       i.id as item_id, i.code as item_code, i.name as item_name, i.unit, m.quantity, m.document, m.comment, m.reversal,
                       s.id as shift_id, s.shift_date, s.shift_name, sa.code as asset_code, coalesce(sp.code, tp.code, p.code) as project_code,
                       t.id as task_id, t.number as task_number, t.title as task_title, u.full_name as created_by_name, m.created_at,
                       m.transfer_id, st.number as transfer_number, sr.number as request_number
                from stock_movement m
                         join warehouse w on w.id = m.warehouse_id
                         left join project p on p.id = w.project_id
                         join consumable_item i on i.id = m.item_id
                         left join shift_report r on r.id = m.shift_report_id
                         left join work_shift s on s.id = r.shift_id
                         left join asset sa on sa.id = s.asset_id
                         left join project sp on sp.id = s.project_id
                         left join task t on t.id = m.task_id
                         left join project tp on tp.id = t.project_id
                         left join app_user u on u.id = m.created_by
                         left join stock_transfer st on st.id = m.transfer_id
                         left join supply_request sr on sr.id = m.request_id
                where (w.project_id is null or p.id is not null)
                """);
        List<Object> params = new ArrayList<>();
        filters(sql, params, warehouseId, projectId, itemId);
        if (from != null) {
            sql.append(" and m.happened_on >= ?");
            params.add(from);
        }
        if (to != null) {
            sql.append(" and m.happened_on <= ?");
            params.add(to);
        }
        sql.append(" order by m.happened_on desc, m.created_at desc limit 2000");
        return db.sql(sql.toString()).params(params).query(this::movement).list();
    }

    @Transactional
    public List<MovementView> receive(ReceiptRequest request) {
        WarehouseView warehouse = openWarehouse(request.warehouseId());
        Map<String, String> errors = new LinkedHashMap<>();
        for (int i = 0; i < request.lines().size(); i++) {
            ReceiptLine line = request.lines().get(i);
            if (!itemExists(line.itemId())) {
                errors.put("lines[" + i + "].itemId", "not_found");
            }
            if (line.quantity().signum() <= 0) {
                errors.put("lines[" + i + "].quantity", "too_small");
            }
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        if (request.requestId() != null) {
            String status = db.sql("select status from supply_request where id = ?").param(request.requestId())
                    .query(String.class).optional().orElseThrow(() -> ApiException.validation("requestId", "not_found"));
            if ("done".equals(status) || "cancelled".equals(status)) {
                throw ApiException.conflict("request_closed");
            }
        }
        UUID batch = UUID.randomUUID();
        List<UUID> ids = new ArrayList<>();
        Map<UUID, BigDecimal> received = new LinkedHashMap<>();
        for (ReceiptLine line : request.lines()) {
            ids.add(insert(warehouse.id(), line.itemId(), line.quantity(), "receipt", request.date(), blankToNull(request.document()),
                    blankToNull(line.comment()) != null ? line.comment().trim() : blankToNull(request.comment()), false, batch,
                    null, null, null, request.requestId()));
            received.merge(line.itemId(), line.quantity(), BigDecimal::add);
        }
        if (request.requestId() != null) {
            addReceived(request.requestId(), received);
        }
        audit.record("warehouse", warehouse.id(), "receipt", Map.of("batch", batch, "lines", request.lines().size(),
                "document", request.document() == null ? "" : request.document()));
        return movementsById(ids);
    }

    @Transactional
    public InventoryResult inventory(InventoryRequest request) {
        WarehouseView warehouse = openWarehouse(request.warehouseId());
        if (!itemExists(request.itemId())) {
            throw ApiException.validation("itemId", "not_found");
        }
        if (request.actualQuantity().signum() < 0) {
            throw ApiException.validation("actualQuantity", "too_small");
        }
        BigDecimal before = db.sql("select coalesce(sum(quantity), 0) from stock_movement where warehouse_id = ? and item_id = ?")
                .params(warehouse.id(), request.itemId()).query(BigDecimal.class).single();
        BigDecimal difference = request.actualQuantity().subtract(before);
        if (difference.signum() != 0) {
            insert(warehouse.id(), request.itemId(), difference, "inventory", request.date(), null, request.reason().trim(), false,
                    null, null, null);
            audit.record("warehouse", warehouse.id(), "inventory", Map.of("itemId", request.itemId(), "before", before,
                    "actual", request.actualQuantity()));
        }
        return new InventoryResult(before, request.actualQuantity(), difference);
    }

    // ---------------------------------------------------------------- заявки: виконання

    /**
     * Отримане за заявкою (надходження або отримане переміщення): у рядки заявки тих самих позицій, статус —
     * «виконано», коли отримано все, інакше «частково виконано».
     */
    void addReceived(UUID requestId, Map<UUID, BigDecimal> received) {
        received.forEach((item, quantity) -> db.sql("""
                        update supply_request_line set received = received + ?
                        where id = (select id from supply_request_line where request_id = ? and item_id = ?
                                    order by sort_order limit 1)
                        """)
                .params(quantity, requestId, item).update());
        Boolean done = db.sql("select bool_and(received >= quantity) from supply_request_line where request_id = ?")
                .param(requestId).query(Boolean.class).single();
        Boolean any = db.sql("select bool_or(received > 0) from supply_request_line where request_id = ?")
                .param(requestId).query(Boolean.class).single();
        String status = Boolean.TRUE.equals(done) ? "done" : Boolean.TRUE.equals(any) ? "partial" : null;
        if (status != null) {
            db.sql("update supply_request set status = ?, updated_at = now() where id = ? and status not in ('done', 'cancelled')")
                    .params(status, requestId).update();
        }
    }

    WarehouseView openWarehouseForUse(UUID id) {
        return openWarehouse(id);
    }

    boolean itemExistsForUse(UUID id) {
        return itemExists(id);
    }

    BigDecimal balance(UUID warehouseId, UUID itemId) {
        return db.sql("select coalesce(sum(quantity), 0) from stock_movement where warehouse_id = ? and item_id = ?")
                .params(warehouseId, itemId).query(BigDecimal.class).single();
    }

    // ---------------------------------------------------------------- надходження з Excel / CSV

    /** «Дизельне паливо (diesel)» — значення списку «Позиція» в шаблоні. */
    private static String itemLabel(Map<String, String> name, String code, String lang) {
        String text = name.getOrDefault(lang, null);
        if (text == null || text.isBlank()) {
            text = name.values().stream().filter(v -> v != null && !v.isBlank()).findFirst().orElse(code);
        }
        return text + " (" + code + ")";
    }

    private record CatalogItem(UUID id, String code, Map<String, String> name) {
    }

    private List<CatalogItem> catalog() {
        return db.sql("select id, code, name from consumable_item where archived_at is null order by code")
                .query((rs, n) -> new CatalogItem(rs.getObject("id", UUID.class), rs.getString("code"),
                        json.readValue(rs.getString("name"), NAMES)))
                .list();
    }

    /** Шаблон надходження: «Позиція» — випадаючий список наявних позицій, «Кількість», «Коментар». */
    public com.safetics.core.export.TableExport.File receiptTemplate(String lang) {
        boolean uk = !"en".equals(lang);
        List<String> header = uk ? List.of("Позиція", "Кількість", "Коментар") : List.of("Item", "Quantity", "Comment");
        List<String> labels = catalog().stream().map(i -> itemLabel(i.name(), i.code(), lang)).toList();
        return new com.safetics.core.export.TableExport.File("safetics-receipt.xlsx", com.safetics.core.export.TableExport.XLSX,
                com.safetics.core.export.TableExport.xlsx(new com.safetics.core.export.TableExport.Table(header, List.of()),
                        uk ? "Надходження" : "Receipt", List.of(new com.safetics.core.export.TableExport.Validation(0, labels))));
    }

    /**
     * Рядки надходження з файлу: позиція — за кодом у дужках («Назва (code)»), кодом або однозначною назвою;
     * кількість > 0 (кома або крапка). Нічого не записує — рядки йдуть у форму надходження.
     */
    public WarehouseDtos.ReceiptFileResult parseReceipt(com.safetics.core.export.TableImport.Sheet sheet) {
        int itemCol = sheet.column("Позиція", "Item", "Код позиції", "Code");
        int quantityCol = sheet.column("Кількість", "Quantity");
        int commentCol = sheet.column("Коментар", "Comment");
        if (itemCol < 0 || quantityCol < 0) {
            throw ApiException.validation("file", "missing_columns");
        }
        List<CatalogItem> items = catalog();
        Map<String, CatalogItem> byCode = new HashMap<>();
        Map<String, List<CatalogItem>> byName = new HashMap<>();
        for (CatalogItem item : items) {
            byCode.put(item.code().toLowerCase(java.util.Locale.ROOT), item);
            for (String name : new java.util.HashSet<>(item.name().values())) {
                if (name != null && !name.isBlank()) {
                    byName.computeIfAbsent(name.trim().toLowerCase(java.util.Locale.ROOT), k -> new ArrayList<>()).add(item);
                }
            }
        }
        List<WarehouseDtos.ReceiptFileLine> lines = new ArrayList<>();
        List<WarehouseDtos.ReceiptFileError> errors = new ArrayList<>();
        for (int i = 0; i < sheet.rows().size(); i++) {
            List<String> row = sheet.rows().get(i);
            int rowNumber = i + 2;
            String itemText = com.safetics.core.export.TableImport.Sheet.cell(row, itemCol);
            String quantityText = com.safetics.core.export.TableImport.Sheet.cell(row, quantityCol).replace(" ", "")
                    .replace("\u00a0", "").replace(',', '.');
            CatalogItem item = null;
            if (itemText.isEmpty()) {
                errors.add(new WarehouseDtos.ReceiptFileError(rowNumber, "item", "required", null));
            } else {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\(([^()]+)\\)\\s*$").matcher(itemText);
                if (m.find()) {
                    item = byCode.get(m.group(1).trim().toLowerCase(java.util.Locale.ROOT));
                }
                if (item == null) {
                    item = byCode.get(itemText.toLowerCase(java.util.Locale.ROOT));
                }
                if (item == null) {
                    List<CatalogItem> named = byName.getOrDefault(itemText.toLowerCase(java.util.Locale.ROOT), List.of());
                    if (named.size() == 1) {
                        item = named.getFirst();
                    } else {
                        errors.add(new WarehouseDtos.ReceiptFileError(rowNumber, "item", named.isEmpty() ? "not_found" : "ambiguous",
                                itemText));
                    }
                }
            }
            BigDecimal quantity = null;
            if (quantityText.isEmpty()) {
                errors.add(new WarehouseDtos.ReceiptFileError(rowNumber, "quantity", "required", null));
            } else {
                try {
                    quantity = new BigDecimal(quantityText);
                    if (quantity.signum() <= 0) {
                        errors.add(new WarehouseDtos.ReceiptFileError(rowNumber, "quantity", "too_small", quantityText));
                        quantity = null;
                    }
                } catch (NumberFormatException e) {
                    errors.add(new WarehouseDtos.ReceiptFileError(rowNumber, "quantity", "invalid_number", quantityText));
                }
            }
            if (item != null && quantity != null) {
                String comment = com.safetics.core.export.TableImport.Sheet.cell(row, commentCol);
                lines.add(new WarehouseDtos.ReceiptFileLine(rowNumber, item.id(), quantity, comment.isEmpty() ? null : comment));
            }
        }
        return new WarehouseDtos.ReceiptFileResult(lines, errors);
    }

    // ---------------------------------------------------------------- списання з документів

    /** Після кожної зміни статусу рапорту: витрати рапорту на складі = витрати поданого рапорту (або нуль). */
    @Transactional
    public void syncReport(UUID reportId) {
        asSystem(() -> {
            record Doc(String status, UUID projectId, UUID assetId, LocalDate date) {
            }
            Doc doc = db.sql("""
                            select r.status, s.project_id, s.asset_id, s.shift_date
                            from shift_report r join work_shift s on s.id = r.shift_id where r.id = ?
                            """)
                    .param(reportId)
                    .query((rs, n) -> new Doc(rs.getString("status"), rs.getObject("project_id", UUID.class),
                            rs.getObject("asset_id", UUID.class), rs.getObject("shift_date", LocalDate.class)))
                    .optional().orElse(null);
            if (doc == null) {
                return null;
            }
            Map<UUID, BigDecimal> wanted = POSTED_REPORT.contains(doc.status())
                    ? sums("select item_id, sum(quantity) as quantity from shift_report_consumable where report_id = ? group by item_id",
                    reportId)
                    : Map.of();
            UUID target = post("shift_report_id", reportId, "report", wanted, doc.projectId(), doc.assetId(), doc.date());
            if (target != null) {
                forecast.checkAlerts(List.of(target));
            }
            return null;
        });
    }

    /** Після зміни статусу задачі: витрати задачі списані, поки задача виконана (категорія done). */
    @Transactional
    public void syncTask(UUID taskId) {
        asSystem(() -> {
            record Doc(String category, UUID projectId, UUID assetId, LocalDate date) {
            }
            Doc doc = db.sql("""
                            select status_category, project_id, asset_id, coalesce(actual_end::date, current_date) as day
                            from task where id = ?
                            """)
                    .param(taskId)
                    .query((rs, n) -> new Doc(rs.getString("status_category"), rs.getObject("project_id", UUID.class),
                            rs.getObject("asset_id", UUID.class), rs.getObject("day", LocalDate.class)))
                    .optional().orElse(null);
            if (doc == null) {
                return null;
            }
            boolean posted = "done".equals(doc.category());
            boolean any = posted || Boolean.TRUE.equals(db.sql("select exists (select 1 from stock_movement where task_id = ?)")
                    .param(taskId).query(Boolean.class).single());
            if (!any) {
                return null;
            }
            Map<UUID, BigDecimal> wanted = posted
                    ? sums("select item_id, sum(quantity) as quantity from task_consumable where task_id = ? group by item_id", taskId)
                    : Map.of();
            UUID target = post("task_id", taskId, "task", wanted, doc.projectId(), doc.assetId(), doc.date());
            if (target != null) {
                forecast.checkAlerts(List.of(target));
            }
            return null;
        });
    }

    /**
     * Довести рухи документа до потрібних витрат: на складі списання — різниця, на інших складах (склад змінився)
     * — сторно всього. wanted — витрата (додатна), рухи — з мінусом.
     */
    private UUID post(String column, UUID documentId, String kind, Map<UUID, BigDecimal> wanted, UUID projectId, UUID assetId,
                      LocalDate date) {
        record Posted(UUID warehouseId, UUID itemId, BigDecimal quantity) {
        }
        List<Posted> posted = db.sql("select warehouse_id, item_id, sum(quantity) as quantity from stock_movement where "
                        + column + " = ? group by warehouse_id, item_id having sum(quantity) <> 0")
                .param(documentId)
                .query((rs, n) -> new Posted(rs.getObject("warehouse_id", UUID.class), rs.getObject("item_id", UUID.class),
                        rs.getBigDecimal("quantity")))
                .list();
        if (posted.isEmpty() && wanted.isEmpty()) {
            return null;
        }
        UUID target = resolve(projectId, assetId);
        Map<UUID, BigDecimal> rest = new HashMap<>(wanted);
        for (Posted p : posted) {
            BigDecimal goal = p.warehouseId().equals(target) ? rest.getOrDefault(p.itemId(), BigDecimal.ZERO).negate()
                    : BigDecimal.ZERO;
            if (p.warehouseId().equals(target)) {
                rest.remove(p.itemId());
            }
            BigDecimal delta = goal.subtract(p.quantity());
            if (delta.signum() != 0) {
                insertFor(column, documentId, p.warehouseId(), p.itemId(), delta, kind, date);
            }
        }
        rest.forEach((item, quantity) -> {
            if (quantity.signum() != 0) {
                insertFor(column, documentId, target, item, quantity.negate(), kind, date);
            }
        });
        return target;
    }

    private void insertFor(String column, UUID documentId, UUID warehouseId, UUID itemId, BigDecimal quantity, String kind,
                           LocalDate date) {
        insert(warehouseId, itemId, quantity, kind, date, null, null, quantity.signum() > 0, null,
                "shift_report_id".equals(column) ? documentId : null, "task_id".equals(column) ? documentId : null);
    }

    /** Склад списання: склад проєкту обладнання → основний склад проєкту → центральний. */
    private UUID resolve(UUID projectId, UUID assetId) {
        Optional<UUID> found = Optional.empty();
        if (assetId != null) {
            found = db.sql("""
                            select id from warehouse where project_id = ? and asset_id = ? and archived_at is null
                            order by created_at limit 1
                            """)
                    .params(projectId, assetId).query(UUID.class).optional();
        }
        if (found.isEmpty()) {
            found = db.sql("select id from warehouse where project_id = ? and is_default and archived_at is null limit 1")
                    .param(projectId).query(UUID.class).optional();
        }
        return found.orElseGet(this::central);
    }

    /** Центральний склад компанії; немає — створюється. */
    UUID central() {
        Optional<UUID> id = db.sql("select id from warehouse where central").query(UUID.class).optional();
        if (id.isPresent()) {
            return id.get();
        }
        db.sql("insert into warehouse (company_id, name, central) values (?, 'Центральний склад', true) on conflict do nothing")
                .param(TenantContext.requireCompanyId()).update();
        return db.sql("select id from warehouse where central").query(UUID.class).single();
    }

    // ---------------------------------------------------------------- допоміжне

    private UUID insert(UUID warehouseId, UUID itemId, BigDecimal quantity, String kind, LocalDate date, String document,
                        String comment, boolean reversal, UUID batch, UUID reportId, UUID taskId) {
        return insert(warehouseId, itemId, quantity, kind, date, document, comment, reversal, batch, reportId, taskId, null, null);
    }

    /** Рух; transferId — переміщення, requestId — заявка, яку виконує надходження. */
    UUID insert(UUID warehouseId, UUID itemId, BigDecimal quantity, String kind, LocalDate date, String document,
                String comment, boolean reversal, UUID batch, UUID reportId, UUID taskId, UUID transferId, UUID requestId) {
        return db.sql("""
                        insert into stock_movement (company_id, warehouse_id, item_id, quantity, kind, happened_on, document,
                                                    comment, reversal, batch_id, shift_report_id, task_id, transfer_id,
                                                    request_id, created_by)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                        """)
                .params(TenantContext.requireCompanyId(), warehouseId, itemId, quantity, kind, date, document, comment, reversal,
                        batch, reportId, taskId, transferId, requestId,
                        TenantContext.current().map(TenantContext.Tenant::userId).orElse(null))
                .query(UUID.class).single();
    }

    private Map<UUID, BigDecimal> sums(String sql, UUID id) {
        Map<UUID, BigDecimal> result = new LinkedHashMap<>();
        db.sql(sql).param(id)
                .query((rs, n) -> Map.entry(rs.getObject("item_id", UUID.class), rs.getBigDecimal("quantity")))
                .list()
                .forEach(e -> result.put(e.getKey(), e.getValue()));
        return result;
    }

    private List<MovementView> movementsById(List<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return movements(null, null, null, null, null).stream().filter(m -> ids.contains(m.id())).toList();
    }

    private static void filters(StringBuilder sql, List<Object> params, UUID warehouseId, UUID projectId, UUID itemId) {
        if (warehouseId != null) {
            sql.append(" and w.id = ?");
            params.add(warehouseId);
        }
        if (projectId != null) {
            sql.append(" and w.project_id = ?");
            params.add(projectId);
        }
        if (itemId != null) {
            sql.append(" and m.item_id = ?");
            params.add(itemId);
        }
    }

    private WarehouseView openWarehouse(UUID id) {
        WarehouseView warehouse = db.sql(WAREHOUSE_SELECT + " and w.id = ?").param(id).query(this::mapWarehouse).optional()
                .orElseThrow(() -> ApiException.validation("warehouseId", "not_found"));
        if (warehouse.archived()) {
            throw ApiException.validation("warehouseId", "archived");
        }
        return warehouse;
    }

    private void checkProject(UUID projectId) {
        String status = db.sql("select status from project where id = ?").param(projectId).query(String.class).optional()
                .orElseThrow(() -> ApiException.validation("projectId", "not_found"));
        if ("closed".equals(status)) {
            throw ApiException.conflict("project_closed");
        }
    }

    private void checkAsset(UUID projectId, UUID assetId) {
        if (assetId != null && !Boolean.TRUE.equals(db.sql(
                        "select exists (select 1 from equipment_assignment where project_id = ? and asset_id = ?)")
                .params(projectId, assetId).query(Boolean.class).single())) {
            throw ApiException.validation("assetId", "not_on_project");
        }
    }

    private void clearDefault(UUID projectId) {
        db.sql("update warehouse set is_default = false, updated_at = now() where project_id = ? and is_default")
                .param(projectId).update();
    }

    private boolean itemExists(UUID itemId) {
        return Boolean.TRUE.equals(db.sql("select exists (select 1 from consumable_item where id = ?)").param(itemId)
                .query(Boolean.class).single());
    }

    private <T> T asSystem(Supplier<T> action) {
        String previous = db.sql("select coalesce(current_setting('app.system', true), '')").query(String.class).single();
        db.sql("select set_config('app.system', 'on', true)").query(String.class).single();
        try {
            return action.get();
        } finally {
            db.sql("select set_config('app.system', ?, true)").param(previous).query(String.class).single();
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private WarehouseView mapWarehouse(ResultSet rs, int rowNum) throws SQLException {
        return new WarehouseView(rs.getObject("id", UUID.class), rs.getString("name"), rs.getObject("project_id", UUID.class),
                rs.getString("project_code"), rs.getObject("asset_id", UUID.class), rs.getString("asset_code"),
                rs.getBoolean("central"), rs.getBoolean("is_default"), rs.getObject("archived_at") != null);
    }

    private MovementView movement(ResultSet rs, int rowNum) throws SQLException {
        return new MovementView(rs.getObject("id", UUID.class), rs.getObject("happened_on", LocalDate.class), rs.getString("kind"),
                rs.getObject("warehouse_id", UUID.class), rs.getString("warehouse_name"), rs.getObject("item_id", UUID.class),
                rs.getString("item_code"), json.readValue(rs.getString("item_name"), NAMES), rs.getString("unit"),
                rs.getBigDecimal("quantity"), rs.getString("document"), rs.getString("comment"), rs.getBoolean("reversal"),
                rs.getObject("shift_id", UUID.class), rs.getObject("shift_date", LocalDate.class), rs.getString("shift_name"),
                rs.getString("asset_code"), rs.getString("project_code"), rs.getObject("task_id", UUID.class),
                rs.getObject("task_number") == null ? null : rs.getLong("task_number"), rs.getString("task_title"),
                rs.getString("created_by_name"), rs.getObject("created_at", java.time.OffsetDateTime.class),
                rs.getObject("transfer_id", UUID.class), rs.getObject("transfer_number", Integer.class),
                rs.getObject("request_number", Integer.class));
    }
}
