package com.safetics.warehouse;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.safetics.core.audit.AuditService;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;
import com.safetics.warehouse.WarehouseDtos.ReportSerialsView;
import com.safetics.warehouse.WarehouseDtos.SerialChangeRequest;
import com.safetics.warehouse.WarehouseDtos.SerialChangeView;
import com.safetics.warehouse.WarehouseDtos.SerialEventView;
import com.safetics.warehouse.WarehouseDtos.SerialOption;
import com.safetics.warehouse.WarehouseDtos.SerialResourceRow;
import com.safetics.warehouse.WarehouseDtos.SerialInstallRequest;
import com.safetics.warehouse.WarehouseDtos.SerialRef;
import com.safetics.warehouse.WarehouseDtos.SerialRemoveRequest;
import com.safetics.warehouse.WarehouseDtos.SerialUnitView;
import com.safetics.warehouse.WarehouseDtos.SerialWriteOffRequest;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Серійні одиниці (коронки, розширювачі). Номер унікальний у межах позиції. Залишок серійної позиції на складі =
 * кількість її номерів «на складі»: надходження, переміщення й інвентаризація таких позицій — лише з номерами.
 * Встановлення на обладнання — рух install (−1) зі складу одиниці; зняття на склад — uninstall (+1); списання
 * встановленої (знос) — без руху; списання зі складу — write_off (−1). Кожна дія — подія в історії номера.
 */
@Service
public class SerialService {

    private static final TypeReference<Map<String, String>> NAMES = new TypeReference<>() {
    };
    private static final int MAX_SERIAL = 100;

    private static final String SELECT = """
            select u.id, u.item_id, i.code as item_code, i.name as item_name, u.serial_no, u.status, u.warehouse_id,
                   w.name as warehouse_name, p.code as project_code, u.asset_id, a.code as asset_code, u.owner_customer_id,
                   oc.name as owner_name, u.received_on, u.installed_on, u.written_off_on, st.number as transfer_number
            from serial_unit u
                     join consumable_item i on i.id = u.item_id
                     left join warehouse w on w.id = u.warehouse_id
                     left join project p on p.id = w.project_id
                     left join asset a on a.id = u.asset_id
                     left join customer oc on oc.id = u.owner_customer_id
                     left join stock_transfer st on st.id = u.transfer_id
            where (w.id is null or w.project_id is null or p.id is not null)
            """;

    private final JdbcClient db;
    private final JsonMapper json;
    private final AuditService audit;
    private final ForecastService forecast;

    public SerialService(JdbcClient db, JsonMapper json, AuditService audit, ForecastService forecast) {
        this.db = db;
        this.json = json;
        this.audit = audit;
        this.forecast = forecast;
    }

    // ---------------------------------------------------------------- перегляд

    public List<SerialUnitView> list(String status, UUID itemId, UUID warehouseId, UUID assetId, String q) {
        return list(status, itemId, warehouseId, assetId, q, null);
    }

    public List<SerialUnitView> list(String status, UUID itemId, UUID warehouseId, UUID assetId, String q, UUID projectId) {
        StringBuilder sql = new StringBuilder(SELECT);
        List<Object> params = new ArrayList<>();
        if (projectId != null) {
            sql.append(" and (w.project_id = ? or u.asset_id in (select ea.asset_id from equipment_assignment ea where ea.project_id = ?))");
            params.add(projectId);
            params.add(projectId);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" and u.status = ?");
            params.add(status);
        }
        if (itemId != null) {
            sql.append(" and u.item_id = ?");
            params.add(itemId);
        }
        if (warehouseId != null) {
            sql.append(" and u.warehouse_id = ?");
            params.add(warehouseId);
        }
        if (assetId != null) {
            sql.append(" and u.asset_id = ?");
            params.add(assetId);
        }
        if (q != null && !q.isBlank()) {
            sql.append(" and u.serial_no ilike ?");
            params.add("%" + q.trim().replace("%", "\\%").replace("_", "\\_") + "%");
        }
        sql.append(" order by i.code, u.serial_no limit 2000");
        return db.sql(sql.toString()).params(params).query(this::map).list();
    }

    public SerialUnitView get(UUID id) {
        return db.sql(SELECT + " and u.id = ?").param(id).query(this::map).optional().orElseThrow(ApiException::notFound);
    }

    public List<SerialEventView> history(UUID id) {
        get(id);
        return db.sql("""
                        select e.id, e.kind, e.happened_on, w.name as warehouse_name, a.code as asset_code, st.number as transfer_number,
                               e.comment, usr.full_name as created_by_name, e.created_at
                        from serial_unit_event e
                                 left join warehouse w on w.id = e.warehouse_id
                                 left join asset a on a.id = e.asset_id
                                 left join stock_transfer st on st.id = e.transfer_id
                                 left join app_user usr on usr.id = e.created_by
                        where e.unit_id = ?
                        order by e.seq
                        """)
                .param(id)
                .query((rs, n) -> new SerialEventView(rs.getObject("id", UUID.class), rs.getString("kind"),
                        rs.getObject("happened_on", LocalDate.class), rs.getString("warehouse_name"), rs.getString("asset_code"),
                        rs.getObject("transfer_number", Integer.class), rs.getString("comment"), rs.getString("created_by_name"),
                        rs.getObject("created_at", OffsetDateTime.class)))
                .list();
    }

    /** Вільні номери «КОД-0001» для одиниць без заводського номера. */
    public List<String> generate(UUID itemId, int count) {
        if (count < 1 || count > 500) {
            throw ApiException.validation("count", "invalid_option");
        }
        String code = db.sql("select code from consumable_item where id = ? and serial_tracked").param(itemId).query(String.class)
                .optional().orElseThrow(() -> ApiException.validation("itemId", "not_serial"));
        String prefix = code.toUpperCase(Locale.ROOT) + "-";
        int max = db.sql("""
                        select coalesce(max(cast(substring(serial_no from ?) as integer)), 0) from serial_unit
                        where item_id = ? and upper(left(serial_no, ?)) = ? and substring(serial_no from ?) ~ '^[0-9]{1,9}$'
                        """)
                .params(prefix.length() + 1, itemId, prefix.length(), prefix, prefix.length() + 1)
                .query(Integer.class).single();
        List<String> result = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            result.add(prefix + String.format("%04d", max + i));
        }
        return result;
    }

    // ---------------------------------------------------------------- дії

    @Transactional
    public SerialUnitView install(UUID id, SerialInstallRequest request) {
        SerialUnitView unit = get(id);
        if (!"in_stock".equals(unit.status())) {
            throw ApiException.conflict("serial_not_in_stock");
        }
        if (!Boolean.TRUE.equals(db.sql("select exists (select 1 from asset where id = ? and archived_at is null)")
                .param(request.assetId()).query(Boolean.class).single())) {
            throw ApiException.validation("assetId", "not_found");
        }
        movement(unit, unit.warehouseId(), BigDecimal.ONE.negate(), "install", request.date(), blank(request.comment()));
        db.sql("""
                        update serial_unit set status = 'installed', asset_id = ?, installed_on = ?, updated_at = now() where id = ?
                        """)
                .params(request.assetId(), request.date(), id).update();
        event(id, "install", request.date(), unit.warehouseId(), request.assetId(), null, blank(request.comment()));
        audit.record("serial_unit", id, "install", Map.of("serialNo", unit.serialNo(), "assetId", request.assetId()));
        forecast.checkAlerts(List.of(unit.warehouseId()));
        return get(id);
    }

    @Transactional
    public SerialUnitView remove(UUID id, SerialRemoveRequest request) {
        SerialUnitView unit = get(id);
        if (!"installed".equals(unit.status())) {
            throw ApiException.conflict("serial_not_installed");
        }
        String comment = blank(request.comment());
        if (Boolean.TRUE.equals(request.writeOff())) {
            if (comment == null) {
                throw ApiException.validation("comment", "required");
            }
            db.sql("update serial_unit set status = 'written_off', written_off_on = ?, updated_at = now() where id = ?")
                    .params(request.date(), id).update();
            event(id, "remove", request.date(), null, unit.assetId(), null, null);
            event(id, "write_off", request.date(), null, unit.assetId(), null, comment);
        } else {
            UUID target = request.warehouseId() != null ? request.warehouseId() : unit.warehouseId();
            if (target == null || !Boolean.TRUE.equals(db.sql("select exists (select 1 from warehouse where id = ? and archived_at is null)")
                    .param(target).query(Boolean.class).single())) {
                throw ApiException.validation("warehouseId", "not_found");
            }
            movement(unit, target, BigDecimal.ONE, "uninstall", request.date(), comment);
            db.sql("""
                            update serial_unit set status = 'in_stock', warehouse_id = ?, asset_id = null, installed_on = null,
                                                   updated_at = now()
                            where id = ?
                            """)
                    .params(target, id).update();
            event(id, "remove", request.date(), target, unit.assetId(), null, comment);
        }
        audit.record("serial_unit", id, "remove", Map.of("serialNo", unit.serialNo(), "writeOff", request.writeOff()));
        return get(id);
    }

    /** Списати одиницю зі складу (брак, втрата). */
    @Transactional
    public SerialUnitView writeOff(UUID id, SerialWriteOffRequest request) {
        SerialUnitView unit = get(id);
        if (!"in_stock".equals(unit.status())) {
            throw ApiException.conflict("serial_not_in_stock");
        }
        movement(unit, unit.warehouseId(), BigDecimal.ONE.negate(), "write_off", request.date(), request.reason().trim());
        db.sql("update serial_unit set status = 'written_off', written_off_on = ?, updated_at = now() where id = ?")
                .params(request.date(), id).update();
        event(id, "write_off", request.date(), unit.warehouseId(), null, null, request.reason().trim());
        audit.record("serial_unit", id, "write_off", Map.of("serialNo", unit.serialNo()));
        forecast.checkAlerts(List.of(unit.warehouseId()));
        return get(id);
    }

    // ---------------------------------------------------------------- для надходжень, переміщень, інвентаризації

    boolean serialItem(UUID itemId) {
        return Boolean.TRUE.equals(db.sql("select serial_tracked from consumable_item where id = ?").param(itemId)
                .query(Boolean.class).optional().orElse(false));
    }

    /** Нові номери позиції: непорожні, без повторів, ще не в обліку; кількість = кількість номерів. */
    void validateNew(UUID itemId, List<String> serials, BigDecimal quantity, String prefix, Map<String, String> errors) {
        if (serials == null || serials.isEmpty()) {
            errors.put(prefix + "serials", "required");
            return;
        }
        Set<String> seen = new HashSet<>();
        for (String serial : serials) {
            String value = serial == null ? "" : serial.trim();
            if (value.isEmpty() || value.length() > MAX_SERIAL) {
                errors.put(prefix + "serials", "invalid_format");
                return;
            }
            if (!seen.add(value.toLowerCase(Locale.ROOT))) {
                errors.put(prefix + "serials", "duplicate");
                return;
            }
        }
        for (String value : seen) {
            if (Boolean.TRUE.equals(db.sql("select exists (select 1 from serial_unit where item_id = ? and lower(serial_no) = ?)")
                    .params(itemId, value).query(Boolean.class).single())) {
                errors.put(prefix + "serials", "exists");
                return;
            }
        }
        if (quantity != null && quantity.compareTo(BigDecimal.valueOf(serials.size())) != 0) {
            errors.put(prefix + "quantity", "serial_count");
        }
    }

    /** Нові одиниці на складі (надходження або знайдені при інвентаризації). */
    void create(UUID warehouseId, UUID itemId, List<String> serials, UUID owner, LocalDate date, String kind, String comment) {
        for (String serial : serials) {
            UUID id = db.sql("""
                            insert into serial_unit (company_id, item_id, serial_no, owner_customer_id, status, warehouse_id, received_on)
                            values (?, ?, ?, ?, 'in_stock', ?, ?) returning id
                            """)
                    .params(TenantContext.requireCompanyId(), itemId, serial.trim(), owner, warehouseId, date)
                    .query(UUID.class).single();
            event(id, kind, date, warehouseId, null, null, comment);
        }
    }

    /** Одиниці позиції власника на складі (для інвентаризації й переміщення). */
    List<UUID> inStock(UUID warehouseId, UUID itemId, UUID owner) {
        return db.sql("""
                        select id from serial_unit
                        where warehouse_id = ? and item_id = ? and status = 'in_stock' and owner_customer_id is not distinct from ?
                        """)
                .params(warehouseId, itemId, owner).query(UUID.class).list();
    }

    /** Інвентаризація серійної позиції: відсутні — списано («не знайдено»), нові — в облік. Повертає фактичну кількість. */
    BigDecimal inventory(UUID warehouseId, UUID itemId, UUID owner, List<UUID> present, List<String> found, LocalDate date,
                         String reason) {
        List<UUID> units = inStock(warehouseId, itemId, owner);
        Set<UUID> keep = new HashSet<>(present == null ? List.of() : present);
        if (!units.containsAll(keep)) {
            throw ApiException.validation("presentSerials", "not_found");
        }
        List<String> fresh = found == null ? List.of() : found.stream().filter(s -> s != null && !s.isBlank()).toList();
        if (!fresh.isEmpty()) {
            Map<String, String> errors = new LinkedHashMap<>();
            validateNew(itemId, fresh, null, "new", errors);
            if (!errors.isEmpty()) {
                throw ApiException.validation(errors);
            }
        }
        for (UUID unit : units) {
            if (!keep.contains(unit)) {
                db.sql("update serial_unit set status = 'written_off', written_off_on = ?, updated_at = now() where id = ?")
                        .params(date, unit).update();
                event(unit, "inventory_lost", date, warehouseId, null, null, reason);
            }
        }
        create(warehouseId, itemId, fresh, owner, date, "inventory_found", reason);
        return BigDecimal.valueOf(keep.size() + fresh.size());
    }

    /** Одиниці для переміщення: на складі відправника, тієї позиції й власника; кількість = кількість одиниць. */
    void validateTransfer(UUID fromWarehouseId, UUID itemId, UUID owner, List<UUID> serials, BigDecimal quantity, String prefix,
                          Map<String, String> errors) {
        if (serials == null || serials.isEmpty()) {
            errors.put(prefix + "serials", "required");
            return;
        }
        Set<UUID> unique = new HashSet<>(serials);
        if (unique.size() != serials.size() || !inStock(fromWarehouseId, itemId, owner).containsAll(unique)) {
            errors.put(prefix + "serials", "not_in_stock");
            return;
        }
        if (quantity.compareTo(BigDecimal.valueOf(serials.size())) != 0) {
            errors.put(prefix + "quantity", "serial_count");
        }
    }

    void transferOut(UUID transferId, UUID fromWarehouseId, List<UUID> serials, LocalDate date) {
        for (UUID unit : serials) {
            db.sql("update serial_unit set status = 'in_transit', transfer_id = ?, updated_at = now() where id = ?")
                    .params(transferId, unit).update();
            event(unit, "transfer_out", date, fromWarehouseId, null, transferId, null);
        }
    }

    /** Одиниці переміщення в дорозі за позицією. */
    List<UUID> inTransit(UUID transferId, UUID itemId) {
        return db.sql("select id from serial_unit where transfer_id = ? and item_id = ? and status = 'in_transit'")
                .params(transferId, itemId).query(UUID.class).list();
    }

    /** Отримано: received — на склад отримувача; решта в дорозі — списано з причиною розбіжності. */
    void transferIn(UUID transferId, UUID itemId, UUID toWarehouseId, List<UUID> received, LocalDate date, String reason) {
        Set<UUID> got = new HashSet<>(received);
        for (UUID unit : inTransit(transferId, itemId)) {
            if (got.contains(unit)) {
                db.sql("update serial_unit set status = 'in_stock', warehouse_id = ?, updated_at = now() where id = ?")
                        .params(toWarehouseId, unit).update();
                event(unit, "transfer_in", date, toWarehouseId, null, transferId, null);
            } else {
                db.sql("update serial_unit set status = 'written_off', written_off_on = ?, updated_at = now() where id = ?")
                        .params(date, unit).update();
                event(unit, "transfer_lost", date, null, null, transferId, reason);
            }
        }
    }

    void transferCancel(UUID transferId, LocalDate date) {
        for (UUID unit : db.sql("select id from serial_unit where transfer_id = ? and status = 'in_transit'").param(transferId)
                .query(UUID.class).list()) {
            db.sql("update serial_unit set status = 'in_stock', updated_at = now() where id = ?").param(unit).update();
            event(unit, "transfer_cancel", date, null, null, transferId, null);
        }
    }

    /** Номери переміщення за позицією (для перегляду й отримання). */
    List<SerialRef> transferRefs(UUID transferId, UUID itemId) {
        return db.sql("""
                        select distinct u.id, u.serial_no, u.status from serial_unit u
                        where u.item_id = ? and exists (select 1 from serial_unit_event e where e.unit_id = u.id and e.transfer_id = ?)
                        order by u.serial_no
                        """)
                .params(itemId, transferId)
                .query((rs, n) -> new SerialRef(rs.getObject("id", UUID.class), rs.getString("serial_no"), rs.getString("status")))
                .list();
    }

    // ---------------------------------------------------------------- заміна інструменту в рапорті

    /** Обладнання зміни: бурова і вкладене в неї. */
    private List<UUID> rigAssets(UUID rigId) {
        return db.sql("select id from asset where id = ? or parent_id = ?").params(rigId, rigId).query(UUID.class).list();
    }

    public ReportSerialsView reportSerials(UUID reportId, UUID projectId, UUID rigId) {
        List<SerialChangeView> rows = reportId == null ? List.of() : reportRows(reportId);
        List<SerialOption> installed = new ArrayList<>();
        List<SerialOption> available = new ArrayList<>();
        db.sql("""
                        select u.id, u.serial_no, u.item_id, i.name, u.status, a.code as asset_code, w.name as warehouse_name
                        from serial_unit u
                                 join consumable_item i on i.id = u.item_id
                                 left join asset a on a.id = u.asset_id
                                 left join warehouse w on w.id = u.warehouse_id
                        where (u.status = 'installed' and u.asset_id in (select x.id from asset x where x.id = ? or x.parent_id = ?))
                           or (u.status = 'in_stock' and w.project_id = ? and w.archived_at is null)
                        order by i.code, u.serial_no
                        """)
                .params(rigId, rigId, projectId)
                .query((rs, n) -> {
                    boolean on = "installed".equals(rs.getString("status"));
                    SerialOption option = new SerialOption(rs.getObject("id", UUID.class), rs.getString("serial_no"),
                            rs.getObject("item_id", UUID.class), json.readValue(rs.getString("name"), NAMES),
                            on ? rs.getString("asset_code") : rs.getString("warehouse_name"));
                    (on ? installed : available).add(option);
                    return option;
                })
                .list();
        boolean applied = reportId != null && Boolean.TRUE.equals(db.sql(
                "select exists (select 1 from serial_unit_event where shift_report_id = ?)").param(reportId).query(Boolean.class).single());
        return new ReportSerialsView(rows, installed, available, applied);
    }

    private List<SerialChangeView> reportRows(UUID reportId) {
        return db.sql("""
                        select r.action, r.unit_id, u.serial_no, u.item_id, i.name, r.write_off, r.comment
                        from shift_report_serial r join serial_unit u on u.id = r.unit_id join consumable_item i on i.id = u.item_id
                        where r.report_id = ? order by r.sort_order
                        """)
                .param(reportId)
                .query((rs, n) -> new SerialChangeView(rs.getString("action"), rs.getObject("unit_id", UUID.class),
                        rs.getString("serial_no"), rs.getObject("item_id", UUID.class), json.readValue(rs.getString("name"), NAMES),
                        rs.getBoolean("write_off"), rs.getString("comment")))
                .list();
    }

    /** Зберегти рядки «Заміни інструменту» чернетки: зняти — встановлену на буровій, встановити — зі складу проєкту. */
    public void saveReport(UUID reportId, List<SerialChangeRequest> changes, UUID projectId, UUID rigId) {
        Map<String, String> errors = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        ReportSerialsView options = reportSerials(null, projectId, rigId);
        Set<UUID> installed = new HashSet<>(options.installed().stream().map(SerialOption::id).toList());
        Set<UUID> available = new HashSet<>(options.available().stream().map(SerialOption::id).toList());
        for (int i = 0; i < changes.size(); i++) {
            SerialChangeRequest change = changes.get(i);
            String prefix = "serials[" + i + "].";
            if (!"install".equals(change.action()) && !"remove".equals(change.action())) {
                errors.put(prefix + "action", "invalid_option");
            } else if (!seen.add(change.action() + change.unitId())) {
                errors.put(prefix + "unitId", "duplicate");
            } else if ("remove".equals(change.action()) && !installed.contains(change.unitId())) {
                errors.put(prefix + "unitId", "serial_not_installed");
            } else if ("install".equals(change.action()) && !available.contains(change.unitId())) {
                errors.put(prefix + "unitId", "not_in_stock");
            }
            if (Boolean.TRUE.equals(change.writeOff()) && blank(change.comment()) == null) {
                errors.put(prefix + "comment", "required");
            }
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        db.sql("delete from shift_report_serial where report_id = ?").param(reportId).update();
        for (int i = 0; i < changes.size(); i++) {
            SerialChangeRequest change = changes.get(i);
            db.sql("""
                            insert into shift_report_serial (company_id, report_id, action, unit_id, write_off, comment, sort_order)
                            values (?, ?, ?, ?, ?, ?, ?)
                            """)
                    .params(TenantContext.requireCompanyId(), reportId, change.action(), change.unitId(),
                            "remove".equals(change.action()) && Boolean.TRUE.equals(change.writeOff()), blank(change.comment()), i)
                    .update();
        }
    }

    /**
     * Після зміни статусу рапорту: подано — застосувати рядки (спершу зняття, потім встановлення), інакше —
     * відкотити застосоване. Відкат неможливий, якщо з номером після рапорту щось робили — serial_changed.
     */
    void syncReport(UUID reportId, boolean posted, UUID projectId, UUID rigId, LocalDate date) {
        boolean applied = Boolean.TRUE.equals(db.sql("select exists (select 1 from serial_unit_event where shift_report_id = ?)")
                .param(reportId).query(Boolean.class).single());
        if (posted && !applied) {
            apply(reportId, projectId, rigId, date);
        } else if (!posted && applied) {
            revert(reportId);
        }
    }

    private void apply(UUID reportId, UUID projectId, UUID rigId, LocalDate date) {
        List<UUID> assets = rigAssets(rigId);
        List<SerialChangeView> rows = new ArrayList<>(reportRows(reportId));
        rows.sort((a, b) -> Boolean.compare("install".equals(a.action()), "install".equals(b.action())));
        // Знята на склад — на склад проєкту бурової → основний склад проєкту
        UUID home = db.sql("""
                        select id from warehouse where project_id = ? and archived_at is null
                        order by (asset_id = ?) desc nulls last, is_default desc, created_at limit 1
                        """)
                .params(projectId, rigId).query(UUID.class).optional().orElse(null);
        Map<String, String> errors = new LinkedHashMap<>();
        List<SerialChangeView> ordered = reportRows(reportId);
        for (SerialChangeView row : rows) {
            SerialUnitView unit = get(row.unitId());
            String key = "serials[" + ordered.indexOf(row) + "].unitId";
            if ("remove".equals(row.action())) {
                if (!"installed".equals(unit.status()) || !assets.contains(unit.assetId())) {
                    errors.put(key, "serial_not_installed");
                    continue;
                }
                if (row.writeOff()) {
                    db.sql("update serial_unit set status = 'written_off', written_off_on = ?, updated_at = now() where id = ?")
                            .params(date, unit.id()).update();
                    reportEvent(unit.id(), "remove", date, null, unit.assetId(), reportId, null);
                    reportEvent(unit.id(), "write_off", date, null, unit.assetId(), reportId, row.comment());
                } else {
                    UUID target = home != null ? home : unit.warehouseId();
                    reportMovement(unit, target, BigDecimal.ONE, "uninstall", date, reportId, false);
                    db.sql("""
                                    update serial_unit set status = 'in_stock', warehouse_id = ?, asset_id = null, installed_on = null,
                                                           updated_at = now()
                                    where id = ?
                                    """)
                            .params(target, unit.id()).update();
                    reportEvent(unit.id(), "remove", date, target, unit.assetId(), reportId, row.comment());
                }
            } else {
                boolean inProject = "in_stock".equals(unit.status()) && Boolean.TRUE.equals(db.sql(
                                "select exists (select 1 from warehouse where id = ? and project_id = ?)")
                        .params(unit.warehouseId(), projectId).query(Boolean.class).single());
                if (!inProject) {
                    errors.put(key, "not_in_stock");
                    continue;
                }
                reportMovement(unit, unit.warehouseId(), BigDecimal.ONE.negate(), "install", date, reportId, false);
                db.sql("update serial_unit set status = 'installed', asset_id = ?, installed_on = ?, updated_at = now() where id = ?")
                        .params(rigId, date, unit.id()).update();
                reportEvent(unit.id(), "install", date, unit.warehouseId(), rigId, reportId, row.comment());
            }
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
    }

    private void revert(UUID reportId) {
        record Applied(UUID id, UUID unitId, String kind, UUID warehouseId, UUID assetId, long seq) {
        }
        List<Applied> events = db.sql("""
                        select id, unit_id, kind, warehouse_id, asset_id, seq from serial_unit_event
                        where shift_report_id = ? order by seq desc
                        """)
                .param(reportId)
                .query((rs, n) -> new Applied(rs.getObject("id", UUID.class), rs.getObject("unit_id", UUID.class), rs.getString("kind"),
                        rs.getObject("warehouse_id", UUID.class), rs.getObject("asset_id", UUID.class),
                        rs.getLong("seq")))
                .list();
        for (Applied event : events) {
            boolean later = Boolean.TRUE.equals(db.sql("""
                            select exists (select 1 from serial_unit_event
                                           where unit_id = ? and seq > ? and shift_report_id is distinct from ?)
                            """)
                    .params(event.unitId(), event.seq(), reportId).query(Boolean.class).single());
            if (later) {
                throw ApiException.conflict("serial_changed");
            }
        }
        for (Applied event : events) {
            SerialUnitView unit = get(event.unitId());
            switch (event.kind()) {
                case "install" -> {
                    reportMovement(unit, event.warehouseId(), BigDecimal.ONE, "install", null, reportId, true);
                    db.sql("""
                                    update serial_unit set status = 'in_stock', warehouse_id = ?, asset_id = null, installed_on = null,
                                                           updated_at = now()
                                    where id = ?
                                    """)
                            .params(event.warehouseId(), unit.id()).update();
                }
                case "write_off" -> db.sql("update serial_unit set status = 'installed', written_off_on = null, updated_at = now() where id = ?")
                        .param(unit.id()).update();
                case "remove" -> {
                    if (event.warehouseId() != null) {
                        reportMovement(unit, event.warehouseId(), BigDecimal.ONE.negate(), "uninstall", null, reportId, true);
                    }
                    LocalDate installedOn = db.sql("""
                                    select happened_on from serial_unit_event
                                    where unit_id = ? and kind = 'install' and seq < ? order by seq desc limit 1
                                    """)
                            .params(unit.id(), event.seq()).query(LocalDate.class).optional().orElse(null);
                    db.sql("""
                                    update serial_unit set status = 'installed', asset_id = ?, installed_on = ?, updated_at = now()
                                    where id = ?
                                    """)
                            .params(event.assetId(), installedOn, unit.id()).update();
                }
                default -> {
                }
            }
            db.sql("delete from serial_unit_event where id = ?").param(event.id()).update();
        }
    }

    /** Рух рапорту (shift_report_id); date порожня — дата сторно = сьогодні. */
    private void reportMovement(SerialUnitView unit, UUID warehouseId, BigDecimal quantity, String kind, LocalDate date, UUID reportId,
                                boolean reversal) {
        db.sql("""
                        insert into stock_movement (company_id, warehouse_id, item_id, quantity, kind, happened_on, document, comment,
                                                    reversal, owner_customer_id, serial_unit_id, shift_report_id, created_by)
                        values (?, ?, ?, ?, ?, ?, ?, null, ?, ?, ?, ?, ?)
                        """)
                .params(TenantContext.requireCompanyId(), warehouseId, unit.itemId(), quantity, kind, date == null ? LocalDate.now() : date,
                        unit.serialNo(), reversal, unit.ownerCustomerId(), unit.id(), reportId,
                        TenantContext.current().map(TenantContext.Tenant::userId).orElse(null))
                .update();
    }

    private void reportEvent(UUID unitId, String kind, LocalDate date, UUID warehouseId, UUID assetId, UUID reportId, String comment) {
        db.sql("""
                        insert into serial_unit_event (company_id, unit_id, kind, happened_on, warehouse_id, asset_id, shift_report_id,
                                                       comment, created_by)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(TenantContext.requireCompanyId(), unitId, kind, date, warehouseId, assetId, reportId, comment,
                        TenantContext.current().map(TenantContext.Tenant::userId).orElse(null))
                .update();
    }

    // ---------------------------------------------------------------- ресурс

    private record Period(UUID assetId, LocalDate from, LocalDate to) {
    }

    /** Періоди встановлення з історії: install → наступне remove (або досі). */
    private List<Period> periods(UUID unitId) {
        List<Period> result = new ArrayList<>();
        UUID asset = null;
        LocalDate from = null;
        for (Object[] e : db.sql("""
                        select kind, asset_id, happened_on from serial_unit_event
                        where unit_id = ? and kind in ('install', 'remove') order by seq
                        """)
                .param(unitId)
                .query((rs, n) -> new Object[] {rs.getString("kind"), rs.getObject("asset_id", UUID.class),
                        rs.getObject("happened_on", LocalDate.class)})
                .list()) {
            if ("install".equals(e[0])) {
                asset = (UUID) e[1];
                from = (LocalDate) e[2];
            } else if (asset != null) {
                result.add(new Period(asset, from, (LocalDate) e[2]));
                asset = null;
            }
        }
        if (asset != null) {
            result.add(new Period(asset, from, null));
        }
        return result;
    }

    /**
     * Ресурс одиниці: зміни й метри інтервалів буріння поданих рапортів обладнання (і його бурової), поки встановлена.
     * День зняття належить новій одиниці (зняли й поставили в ту саму зміну), крім установлення й зняття в один день.
     */
    public SerialResourceRow resource(UUID unitId) {
        SerialUnitView unit = get(unitId);
        int shifts = 0;
        BigDecimal metres = BigDecimal.ZERO;
        LocalDate first = null;
        String assetCode = unit.assetCode();
        for (Period p : periods(unitId)) {
            first = first == null ? p.from() : first;
            boolean sameDay = p.to() != null && p.to().equals(p.from());
            Object[] sums = db.sql("""
                            select count(distinct s.id) as shifts, coalesce(sum(v.depth_to - v.depth_from), 0) as metres
                            from work_shift s
                                     join shift_report r on r.shift_id = s.id and r.status in ('submitted', 'corrected', 'accepted')
                                     left join shift_report_volume v on v.report_id = r.id and v.kind = 'interval'
                            where (s.asset_id = ? or s.asset_id = (select parent_id from asset where id = ?))
                              and s.shift_date >= ? and (cast(? as date) is null or s.shift_date < ? or (? and s.shift_date = ?))
                            """)
                    .params(p.assetId(), p.assetId(), p.from(), p.to(), p.to(), sameDay, p.to())
                    .query((rs, n) -> new Object[] {rs.getInt("shifts"), rs.getBigDecimal("metres")}).single();
            shifts += (Integer) sums[0];
            metres = metres.add((BigDecimal) sums[1]);
            if (assetCode == null) {
                assetCode = db.sql("select code from asset where id = ?").param(p.assetId()).query(String.class).optional().orElse(null);
            }
        }
        return new SerialResourceRow(unit.id(), unit.itemId(), unit.itemCode(), unit.itemName(), unit.serialNo(), unit.status(),
                assetCode, first, unit.writtenOffOn(), shifts, metres);
    }

    /** Звіт «Ресурс»: одиниці, що стоять зараз, і списані за період (дата списання); itemId — позиція. */
    public List<SerialResourceRow> resourceReport(UUID itemId, LocalDate from, LocalDate to) {
        StringBuilder sql = new StringBuilder("""
                select u.id from serial_unit u
                where exists (select 1 from serial_unit_event e where e.unit_id = u.id and e.kind = 'install')
                  and (u.status = 'installed' or (u.status = 'written_off' and u.written_off_on between ? and ?))
                """);
        List<Object> params = new ArrayList<>(List.of(from, to));
        if (itemId != null) {
            sql.append(" and u.item_id = ?");
            params.add(itemId);
        }
        sql.append(" order by u.written_off_on desc nulls first limit 1000");
        return db.sql(sql.toString()).params(params).query(UUID.class).list().stream().map(this::resource).toList();
    }

    // ---------------------------------------------------------------- допоміжне

    private void movement(SerialUnitView unit, UUID warehouseId, BigDecimal quantity, String kind, LocalDate date, String comment) {
        db.sql("""
                        insert into stock_movement (company_id, warehouse_id, item_id, quantity, kind, happened_on, document, comment,
                                                    reversal, owner_customer_id, serial_unit_id, created_by)
                        values (?, ?, ?, ?, ?, ?, ?, ?, false, ?, ?, ?)
                        """)
                .params(TenantContext.requireCompanyId(), warehouseId, unit.itemId(), quantity, kind, date, unit.serialNo(), comment,
                        unit.ownerCustomerId(), unit.id(), TenantContext.current().map(TenantContext.Tenant::userId).orElse(null))
                .update();
    }

    private void event(UUID unitId, String kind, LocalDate date, UUID warehouseId, UUID assetId, UUID transferId, String comment) {
        db.sql("""
                        insert into serial_unit_event (company_id, unit_id, kind, happened_on, warehouse_id, asset_id, transfer_id,
                                                       comment, created_by)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(TenantContext.requireCompanyId(), unitId, kind, date, warehouseId, assetId, transferId, comment,
                        TenantContext.current().map(TenantContext.Tenant::userId).orElse(null))
                .update();
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private SerialUnitView map(ResultSet rs, int n) throws SQLException {
        return new SerialUnitView(rs.getObject("id", UUID.class), rs.getObject("item_id", UUID.class), rs.getString("item_code"),
                json.readValue(rs.getString("item_name"), NAMES), rs.getString("serial_no"), rs.getString("status"),
                rs.getObject("warehouse_id", UUID.class), rs.getString("warehouse_name"), rs.getString("project_code"),
                rs.getObject("asset_id", UUID.class), rs.getString("asset_code"), rs.getObject("owner_customer_id", UUID.class),
                rs.getString("owner_name"), rs.getObject("received_on", LocalDate.class), rs.getObject("installed_on", LocalDate.class),
                rs.getObject("written_off_on", LocalDate.class), rs.getObject("transfer_number", Integer.class));
    }
}
