package com.safetics.warehouse;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.safetics.alerts.AlertService;
import com.safetics.core.audit.AuditService;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;
import com.safetics.warehouse.FuelDtos.FuelNormRequest;
import com.safetics.warehouse.FuelDtos.FuelNormView;
import com.safetics.warehouse.FuelDtos.FuelRow;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Контроль палива. Норма л/мотогодину — на одиниці обладнання або її типі (одиниця перекриває тип). Очікувана
 * витрата рапорту = Σ (кінець − початок лічильника) × норма обладнання; факт — позиції «Паливо» рапорту.
 * Після подання рапорту відхилення понад допуск (в обидва боки) — алерт менеджерам проєкту.
 */
@Service
public class FuelService {

    public static final BigDecimal DEFAULT_TOLERANCE = BigDecimal.valueOf(15);
    private static final TypeReference<Map<String, String>> NAME = new TypeReference<>() {
    };
    private static final List<String> POSTED = List.of("submitted", "corrected", "accepted");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    /** Норма обладнання a (псевдонім) — з одиниці, інакше з типу. */
    private static final String NORM = """
            (select %2$s from fuel_norm fn
             where fn.asset_id = %1$s.id or fn.asset_type_id = %1$s.asset_type_id
             order by fn.asset_id is null limit 1)
            """;

    private static final String ROWS = """
            select r.id as report_id, s.id as shift_id, s.shift_date, s.shift_name, s.project_id, p.code as project_code,
                   a.id as asset_id, a.code as asset_code, a.name as asset_name,
                   (select m.end_value - m.start_value from shift_report_meter m
                    where m.report_id = r.id and m.asset_id = s.asset_id) as engine_hours,
                   (select sum((m.end_value - m.start_value) * %s)
                    from shift_report_meter m join asset ma on ma.id = m.asset_id
                    where m.report_id = r.id) as expected,
                   (select coalesce(sum(c.quantity), 0)
                    from shift_report_consumable c join consumable_item i on i.id = c.item_id and i.fuel
                    where c.report_id = r.id) as fact,
                   coalesce(%s, %s) as tolerance
            from shift_report r
                     join work_shift s on s.id = r.shift_id
                     join project p on p.id = s.project_id
                     join asset a on a.id = s.asset_id
            where r.status in ('submitted', 'corrected', 'accepted')
            """.formatted(NORM.formatted("ma", "fn.liters_per_hour"), NORM.formatted("a", "fn.tolerance_pct"), DEFAULT_TOLERANCE);

    private final JdbcClient db;
    private final JsonMapper json;
    private final AlertService alerts;
    private final AuditService audit;

    public FuelService(JdbcClient db, JsonMapper json, AlertService alerts, AuditService audit) {
        this.db = db;
        this.json = json;
        this.alerts = alerts;
        this.audit = audit;
    }

    // ---------------------------------------------------------------- норми

    public List<FuelNormView> norms() {
        return db.sql("""
                        select fn.id, fn.asset_type_id, t.name as type_name, fn.asset_id, a.code as asset_code,
                               a.name as asset_name, fn.liters_per_hour, fn.tolerance_pct
                        from fuel_norm fn
                                 left join asset_type t on t.id = fn.asset_type_id
                                 left join asset a on a.id = fn.asset_id
                        order by fn.asset_id is not null, t.code, a.code
                        """)
                .query((rs, n) -> new FuelNormView(rs.getObject("id", UUID.class), rs.getObject("asset_type_id", UUID.class),
                        rs.getString("type_name") == null ? null : json.readValue(rs.getString("type_name"), NAME),
                        rs.getObject("asset_id", UUID.class), rs.getString("asset_code"), rs.getString("asset_name"),
                        rs.getBigDecimal("liters_per_hour"), rs.getBigDecimal("tolerance_pct")))
                .list();
    }

    /** Нова норма або заміна наявної для того самого типу / одиниці. */
    @Transactional
    public FuelNormView saveNorm(FuelNormRequest request) {
        if ((request.assetTypeId() == null) == (request.assetId() == null)) {
            throw ApiException.validation("assetId", "required");
        }
        if (request.litersPerHour().signum() <= 0 || request.litersPerHour().compareTo(BigDecimal.valueOf(100000)) >= 0) {
            throw ApiException.validation("litersPerHour", "too_small");
        }
        BigDecimal tolerance = request.tolerancePct() == null ? DEFAULT_TOLERANCE : request.tolerancePct();
        if (tolerance.signum() < 0 || tolerance.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw ApiException.validation("tolerancePct", "invalid_option");
        }
        String table = request.assetId() != null ? "asset" : "asset_type";
        UUID target = request.assetId() != null ? request.assetId() : request.assetTypeId();
        if (!Boolean.TRUE.equals(db.sql("select exists (select 1 from " + table + " where id = ?)").param(target)
                .query(Boolean.class).single())) {
            throw ApiException.validation(request.assetId() != null ? "assetId" : "assetTypeId", "not_found");
        }
        String column = request.assetId() != null ? "asset_id" : "asset_type_id";
        UUID id = db.sql("select id from fuel_norm where " + column + " = ?").param(target).query(UUID.class).optional()
                .orElse(null);
        if (id == null) {
            id = db.sql("insert into fuel_norm (company_id, " + column + ", liters_per_hour, tolerance_pct) values (?, ?, ?, ?) returning id")
                    .params(TenantContext.requireCompanyId(), target, request.litersPerHour(), tolerance)
                    .query(UUID.class).single();
        } else {
            db.sql("update fuel_norm set liters_per_hour = ?, tolerance_pct = ?, updated_at = now() where id = ?")
                    .params(request.litersPerHour(), tolerance, id).update();
        }
        audit.record("fuel_norm", id, "save", Map.of("litersPerHour", request.litersPerHour(), "tolerancePct", tolerance));
        UUID saved = id;
        return norms().stream().filter(n -> n.id().equals(saved)).findFirst().orElseThrow();
    }

    @Transactional
    public void deleteNorm(UUID id) {
        if (db.sql("delete from fuel_norm where id = ?").param(id).update() == 0) {
            throw ApiException.notFound();
        }
        audit.record("fuel_norm", id, "delete", Map.of());
    }

    // ---------------------------------------------------------------- звіт

    /** Подані рапорти за період (дата зміни) з нормою або списаним паливом; нові зверху. */
    public List<FuelRow> report(LocalDate from, LocalDate to, UUID projectId, UUID assetId) {
        LocalDate end = to == null ? LocalDate.now() : to;
        LocalDate start = from == null ? end.minusDays(30) : from;
        if (start.isAfter(end)) {
            throw ApiException.validation("from", "invalid_range");
        }
        StringBuilder sql = new StringBuilder("select * from (" + ROWS + " and s.shift_date between ? and ?");
        List<Object> params = new ArrayList<>(List.of(start, end));
        if (projectId != null) {
            sql.append(" and s.project_id = ?");
            params.add(projectId);
        }
        if (assetId != null) {
            sql.append(" and s.asset_id = ?");
            params.add(assetId);
        }
        sql.append(") x where x.expected is not null or x.fact > 0 order by x.shift_date desc, x.asset_code, x.shift_name");
        return db.sql(sql.toString()).params(params).query(FuelService::map).list();
    }

    /** Після подання рапорту: відхилення понад допуск — алерт (повторно лише якщо змінилися факт чи норма). */
    @Transactional
    public void checkReport(UUID reportId) {
        FuelRow row = db.sql("select * from (" + ROWS + " and r.id = ?) x").param(reportId).query(FuelService::map)
                .optional().orElse(null);
        if (row == null || !row.exceeded()) {
            return;
        }
        boolean same = Boolean.TRUE.equals(db.sql("""
                        select exists (select 1 from fuel_report_alert where report_id = ? and expected = ? and fact = ?)
                        """)
                .params(reportId, row.expected(), row.fact()).query(Boolean.class).single());
        if (same) {
            return;
        }
        db.sql("""
                        insert into fuel_report_alert (report_id, company_id, expected, fact) values (?, ?, ?, ?)
                        on conflict (report_id) do update set expected = excluded.expected, fact = excluded.fact, created_at = now()
                        """)
                .params(reportId, TenantContext.requireCompanyId(), row.expected(), row.fact()).update();
        String sign = row.deviation().signum() > 0 ? "+" : "";
        String title = "Паливо: " + row.assetCode() + ", " + DAY.format(row.shiftDate()) + " " + row.shiftName()
                + " — факт " + plain(row.fact()) + " л, норма " + plain(row.expected()) + " л"
                + (row.deviationPct() == null ? "" : " (" + sign + plain(row.deviationPct()) + " %)");
        alerts.notifyManagers(row.projectId(), "fuel_deviation", title, null);
    }

    private static String plain(BigDecimal value) {
        return value.setScale(1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    private static FuelRow map(ResultSet rs, int n) throws SQLException {
        BigDecimal expected = rs.getBigDecimal("expected");
        BigDecimal fact = rs.getBigDecimal("fact");
        BigDecimal tolerance = rs.getBigDecimal("tolerance");
        BigDecimal deviation = null;
        BigDecimal pct = null;
        boolean exceeded = false;
        if (expected != null) {
            expected = expected.setScale(2, RoundingMode.HALF_UP);
            deviation = fact.subtract(expected);
            if (expected.signum() > 0) {
                pct = deviation.multiply(BigDecimal.valueOf(100)).divide(expected, 1, RoundingMode.HALF_UP);
                exceeded = pct.abs().compareTo(tolerance) > 0;
            } else {
                exceeded = fact.signum() > 0;
            }
        }
        return new FuelRow(rs.getObject("report_id", UUID.class), rs.getObject("shift_id", UUID.class),
                rs.getObject("shift_date", LocalDate.class), rs.getString("shift_name"), rs.getObject("project_id", UUID.class),
                rs.getString("project_code"), rs.getObject("asset_id", UUID.class), rs.getString("asset_code"),
                rs.getString("asset_name"), rs.getBigDecimal("engine_hours"), expected, fact, deviation, pct, tolerance, exceeded);
    }
}
