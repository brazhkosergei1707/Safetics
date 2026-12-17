package com.safetics.warehouse;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.safetics.alerts.AlertService;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;
import com.safetics.warehouse.WarehouseDtos.ForecastRow;
import com.safetics.warehouse.WarehouseDtos.StockPolicyRequest;
import com.safetics.warehouse.WarehouseDtos.StockPolicyView;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Прогноз днів запасу: середня добова витрата з рапортів і задач за останні N днів (за замовчуванням 14), залишок і
 * «в дорозі», налаштування позиції (термін поставки, страховий запас, мінімум — компанії або складу). Алерти — при
 * погіршенні рівня пари склад × позиція: склад проєкту — менеджерам проєкту, центральний — тим, хто веде склад.
 */
@Service
public class ForecastService {

    public static final int DEFAULT_DAYS = 14;
    private static final TypeReference<Map<String, String>> NAMES = new TypeReference<>() {
    };
    private static final Map<String, Integer> LEVEL = Map.of("ok", 0, "warning", 1, "critical", 2);

    private final JdbcClient db;
    private final JsonMapper json;
    private final AlertService alerts;

    public ForecastService(JdbcClient db, JsonMapper json, AlertService alerts) {
        this.db = db;
        this.json = json;
        this.alerts = alerts;
    }

    private record Policy(Integer lead, Integer safety, BigDecimal min) {
    }

    /** Прогноз (спершу критичні, далі за днями); warehouseIds — обмежити складами (null — усі видимі). */
    public List<ForecastRow> forecast(UUID warehouseId, UUID projectId, int days, Collection<UUID> warehouseIds) {
        if (days < 1 || days > 365) {
            throw ApiException.validation("days", "invalid_option");
        }
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        StringBuilder sql = new StringBuilder("""
                with base as (
                    select warehouse_id, item_id, quantity as on_hand, 0::numeric as transit, 0::numeric as used
                    from stock_movement
                    union all
                    select t.to_warehouse_id, l.item_id, 0, l.quantity, 0
                    from stock_transfer t join stock_transfer_line l on l.transfer_id = t.id
                    where t.status = 'sent'
                    union all
                    select warehouse_id, item_id, 0, 0, -quantity
                    from stock_movement
                    where kind in ('report', 'task', 'install', 'uninstall') and happened_on > ?
                )
                select w.id as warehouse_id, w.name as warehouse_name, w.central, p.code as project_code,
                       i.id as item_id, i.code as item_code, i.name as item_name, i.unit,
                       sum(b.on_hand) as on_hand, sum(b.transit) as transit, sum(b.used) as used
                from base b
                         join warehouse w on w.id = b.warehouse_id and w.archived_at is null
                         left join project p on p.id = w.project_id
                         join consumable_item i on i.id = b.item_id
                where (w.project_id is null or p.id is not null)
                """);
        // Без верхньої межі: дата витрати задачі — за часовим поясом сесії БД, «сьогодні» тут — UTC; біля півночі
        // витрата могла бути вже «завтра»
        List<Object> params = new ArrayList<>(List.of(today.minusDays(days)));
        if (warehouseId != null) {
            sql.append(" and w.id = ?");
            params.add(warehouseId);
        }
        if (projectId != null) {
            sql.append(" and w.project_id = ?");
            params.add(projectId);
        }
        if (warehouseIds != null) {
            if (warehouseIds.isEmpty()) {
                return List.of();
            }
            sql.append(" and w.id in (").append(String.join(", ", warehouseIds.stream().map(x -> "?").toList())).append(')');
            params.addAll(warehouseIds);
        }
        sql.append("""
                 group by w.id, w.name, w.central, p.code, i.id, i.code, i.name, i.unit
                 having sum(b.on_hand) <> 0 or sum(b.transit) <> 0 or sum(b.used) <> 0
                """);
        Map<String, Policy> policies = policies();
        BigDecimal span = BigDecimal.valueOf(days);
        List<ForecastRow> rows = db.sql(sql.toString()).params(params).query((rs, n) -> {
            UUID warehouse = rs.getObject("warehouse_id", UUID.class);
            UUID item = rs.getObject("item_id", UUID.class);
            BigDecimal onHand = rs.getBigDecimal("on_hand");
            BigDecimal transit = rs.getBigDecimal("transit");
            BigDecimal daily = rs.getBigDecimal("used").max(BigDecimal.ZERO).divide(span, 3, RoundingMode.HALF_UP);
            Policy own = policies.get(warehouse + "/" + item);
            Policy common = policies.get("/" + item);
            Integer lead = own != null && own.lead() != null ? own.lead() : common == null ? null : common.lead();
            Integer safety = own != null && own.safety() != null ? own.safety() : common == null ? null : common.safety();
            BigDecimal min = own != null && own.min() != null ? own.min() : common == null ? null : common.min();
            BigDecimal available = onHand.add(transit);
            BigDecimal daysLeft = daily.signum() > 0 ? available.max(BigDecimal.ZERO).divide(daily, 1, RoundingMode.HALF_UP) : null;
            LocalDate runOut = daysLeft == null ? null : today.plusDays(daysLeft.setScale(0, RoundingMode.FLOOR).longValue());
            String status = "ok";
            if (daysLeft != null && lead != null && daysLeft.compareTo(BigDecimal.valueOf(lead)) < 0) {
                status = "critical";
            } else if ((daysLeft != null && lead != null
                    && daysLeft.compareTo(BigDecimal.valueOf(lead + (safety == null ? 0 : safety))) < 0)
                    || (min != null && available.compareTo(min) < 0)) {
                status = "warning";
            }
            BigDecimal recommended = null;
            if (!"ok".equals(status)) {
                BigDecimal need = lead == null ? BigDecimal.ZERO
                        : daily.multiply(BigDecimal.valueOf(lead + (safety == null ? 0 : safety))).subtract(available);
                if (min != null) {
                    need = need.max(min.subtract(available));
                }
                recommended = need.signum() > 0 ? need.setScale(0, RoundingMode.CEILING) : null;
            }
            return new ForecastRow(warehouse, rs.getBoolean("central") ? "Центральний склад" : rs.getString("warehouse_name"),
                    rs.getBoolean("central"), rs.getString("project_code"), item, rs.getString("item_code"),
                    json.readValue(rs.getString("item_name"), NAMES), rs.getString("unit"), onHand, transit, daily, daysLeft,
                    runOut, lead, safety, min, own != null, status, recommended);
        }).list();
        List<ForecastRow> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparing((ForecastRow r) -> -LEVEL.get(r.status()))
                .thenComparing(r -> r.daysLeft() == null ? BigDecimal.valueOf(Long.MAX_VALUE) : r.daysLeft())
                .thenComparing(ForecastRow::warehouseName).thenComparing(ForecastRow::itemCode));
        return sorted;
    }

    // ---------------------------------------------------------------- налаштування позицій

    public List<StockPolicyView> policyList() {
        return db.sql("select warehouse_id, item_id, lead_days, safety_days, min_quantity from stock_policy order by item_id")
                .query((rs, n) -> new StockPolicyView(rs.getObject("warehouse_id", UUID.class), rs.getObject("item_id", UUID.class),
                        rs.getObject("lead_days", Integer.class), rs.getObject("safety_days", Integer.class),
                        rs.getBigDecimal("min_quantity")))
                .list();
    }

    @Transactional
    public StockPolicyView savePolicy(StockPolicyRequest request) {
        if ((request.leadDays() != null && request.leadDays() < 0) || (request.safetyDays() != null && request.safetyDays() < 0)) {
            throw ApiException.validation("leadDays", "too_small");
        }
        if (request.minQuantity() != null && request.minQuantity().signum() < 0) {
            throw ApiException.validation("minQuantity", "too_small");
        }
        String where = request.warehouseId() == null ? "warehouse_id is null and item_id = ?" : "warehouse_id = ? and item_id = ?";
        List<Object> key = request.warehouseId() == null ? List.of(request.itemId()) : List.of(request.warehouseId(), request.itemId());
        db.sql("delete from stock_policy where " + where).params(key).update();
        if (request.leadDays() != null || request.safetyDays() != null || request.minQuantity() != null) {
            db.sql("""
                            insert into stock_policy (company_id, warehouse_id, item_id, lead_days, safety_days, min_quantity)
                            values (?, ?, ?, ?, ?, ?)
                            """)
                    .params(TenantContext.requireCompanyId(), request.warehouseId(), request.itemId(), request.leadDays(),
                            request.safetyDays(), request.minQuantity())
                    .update();
        }
        return new StockPolicyView(request.warehouseId(), request.itemId(), request.leadDays(), request.safetyDays(),
                request.minQuantity());
    }

    private Map<String, Policy> policies() {
        Map<String, Policy> result = new HashMap<>();
        for (StockPolicyView p : policyList()) {
            result.put((p.warehouseId() == null ? "" : p.warehouseId().toString()) + "/" + p.itemId(),
                    new Policy(p.leadDays(), p.safetyDays(), p.minQuantity()));
        }
        return result;
    }

    // ---------------------------------------------------------------- алерти

    /**
     * Перерахувати рівні тривоги складів (null — усіх) і надіслати алерти, де рівень погіршився. Від імені
     * системи (склади всіх проєктів). Повертає кількість нових тривог.
     */
    @Transactional
    public int checkAlerts(Collection<UUID> warehouseIds) {
        String previous = db.sql("select coalesce(current_setting('app.system', true), '')").query(String.class).single();
        db.sql("select set_config('app.system', 'on', true)").query(String.class).single();
        try {
            Map<String, String> states = new HashMap<>();
            db.sql("select warehouse_id, item_id, level from stock_alert_state")
                    .query((rs, n) -> Map.entry(rs.getObject("warehouse_id", UUID.class) + "/" + rs.getObject("item_id", UUID.class),
                            rs.getString("level")))
                    .list().forEach(e -> states.put(e.getKey(), e.getValue()));
            int raised = 0;
            for (ForecastRow row : forecast(null, null, DEFAULT_DAYS, warehouseIds)) {
                String key = row.warehouseId() + "/" + row.itemId();
                String before = states.getOrDefault(key, "ok");
                if (before.equals(row.status())) {
                    continue;
                }
                db.sql("""
                                insert into stock_alert_state (company_id, warehouse_id, item_id, level) values (?, ?, ?, ?)
                                on conflict (warehouse_id, item_id) do update set level = excluded.level, updated_at = now()
                                """)
                        .params(TenantContext.requireCompanyId(), row.warehouseId(), row.itemId(), row.status()).update();
                if (LEVEL.get(row.status()) > LEVEL.get(before)) {
                    notify(row);
                    raised++;
                }
            }
            return raised;
        } finally {
            db.sql("select set_config('app.system', ?, true)").param(previous).query(String.class).single();
        }
    }

    private void notify(ForecastRow row) {
        String item = row.itemName().getOrDefault("uk", row.itemName().values().stream().findFirst().orElse(row.itemCode()));
        String level = "critical".equals(row.status()) ? "критично" : "увага";
        String title = row.warehouseName() + ": " + item + " — " + level
                + (row.daysLeft() != null ? ", днів запасу " + row.daysLeft().stripTrailingZeros().toPlainString() : "");
        String kind = "critical".equals(row.status()) ? "stock_critical" : "stock_warning";
        UUID project = db.sql("select project_id from warehouse where id = ? and project_id is not null").param(row.warehouseId())
                .query(UUID.class).optional().orElse(null);
        if (project != null) {
            alerts.notifyManagers(project, kind, title, null);
        } else {
            List<UUID> keepers = db.sql("""
                            select distinct m.user_id
                            from membership m
                            where m.company_id = ? and m.status = 'active'
                              and member_has_permission(m.company_id, m.user_id, 'warehouse.receipt')
                            """)
                    .param(TenantContext.requireCompanyId()).query(UUID.class).list();
            alerts.notifyUsers(null, kind, title, null, keepers);
        }
    }
}
