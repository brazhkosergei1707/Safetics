package com.safetics.reports;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import com.safetics.services.ServiceDtos.ServiceProgress;

/**
 * Обсяг робіт послуги з рядків журналу (shift_report_volume, у базовій одиниці) і окремої секції «Обсяги»
 * (в одиниці типу): виконано, залишок і % від обсягу за договором, продуктивність, для інтервалу —
 * досягнута глибина й пробурені метри. Рахується за всіма збереженими рапортами (будь-якої бригади —
 * від імені системи; доступ до послуги перевіряє той, хто викликає).
 */
@Service
public class VolumeService {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal SIXTY = BigDecimal.valueOf(60);

    private record Row(String codeUnit, String kind, BigDecimal quantity, BigDecimal depth, long minutes) {
    }

    private final JdbcClient db;

    public VolumeService(JdbcClient db) {
        this.db = db;
    }

    public ServiceProgress progress(UUID serviceId) {
        return asSystem(() -> {
            Object[] service = db.sql("""
                            select st.unit, coalesce(s.contract_quantity, st.contract_quantity) as contract
                            from service s join service_type st on st.id = s.service_type_id
                            where s.id = ?
                            """)
                    .param(serviceId)
                    .query((rs, n) -> new Object[] {rs.getString("unit"), rs.getBigDecimal("contract")})
                    .optional().orElse(new Object[] {null, null});
            String typeUnit = (String) service[0];
            BigDecimal contractBase = (BigDecimal) service[1];
            // Старі інтервали без рядка журналу — метри
            List<Row> rows = db.sql("""
                            select coalesce(ac.unit, 'm') as code_unit, v.kind, sum(v.quantity) as quantity,
                                   max(v.depth_to) as depth, coalesce(sum(t.end_minute - t.start_minute), 0) as minutes
                            from shift_report_volume v
                                     left join shift_report_time t on t.id = v.time_id
                                     left join activity_code ac on ac.id = t.activity_code_id
                            where v.service_id = ?
                            group by 1, 2
                            """)
                    .param(serviceId)
                    .query((rs, n) -> new Row(rs.getString("code_unit"), rs.getString("kind"), rs.getBigDecimal("quantity"),
                            rs.getBigDecimal("depth"), rs.getLong("minutes")))
                    .list();
            BigDecimal legacy = db.sql("select coalesce(sum(quantity), 0) from shift_report_quantity where service_id = ?")
                    .param(serviceId).query(BigDecimal.class).single();

            String unit = Units.dimension(typeUnit).isPresent() || rows.isEmpty() ? typeUnit
                    : Units.reportUnit(typeUnit, rows.getFirst().codeUnit());
            BigDecimal doneBase = BigDecimal.ZERO;
            long minutes = 0;
            BigDecimal depth = null;
            BigDecimal meters = null;
            for (Row row : rows) {
                if ("interval".equals(row.kind())) {
                    meters = (meters == null ? BigDecimal.ZERO : meters).add(row.quantity());
                    depth = depth == null || (row.depth() != null && row.depth().compareTo(depth) > 0) ? row.depth() : depth;
                }
                if (Units.sameDimension(row.codeUnit(), unit)) {
                    doneBase = doneBase.add(row.quantity());
                    minutes += row.minutes();
                }
            }
            BigDecimal done;
            if (Units.dimension(unit).isPresent()) {
                if (legacy.signum() > 0 && Units.sameDimension(typeUnit, unit)) {
                    doneBase = doneBase.add(Units.toBase(typeUnit, legacy));
                }
                done = Units.fromBase(unit, doneBase);
            } else {
                done = legacy.setScale(3, RoundingMode.HALF_UP);
            }
            BigDecimal contract = contractBase == null ? null : Units.fromBase(typeUnit, contractBase);
            if (contract != null && !java.util.Objects.equals(unit, typeUnit)) {
                contract = null;
            }
            BigDecimal remaining = contract == null ? null : contract.subtract(done).max(BigDecimal.ZERO);
            BigDecimal percent = contract == null || contract.signum() == 0 ? null
                    : done.multiply(HUNDRED).divide(contract, 1, RoundingMode.HALF_UP);
            BigDecimal productivity = minutes == 0 ? null
                    : done.multiply(SIXTY).divide(BigDecimal.valueOf(minutes), 3, RoundingMode.HALF_UP);
            return new ServiceProgress(serviceId, unit, Units.plain(done), Units.plain(contract), Units.plain(remaining),
                    percent, contract != null && done.compareTo(contract) > 0, minutes, Units.plain(productivity),
                    depth, Units.plain(meters));
        });
    }

    /** Продуктивність: обсяг за годину (порожньо без часу). */
    public static BigDecimal productivity(BigDecimal quantity, long minutes) {
        return minutes <= 0 || quantity == null ? null
                : Units.plain(quantity.multiply(SIXTY).divide(BigDecimal.valueOf(minutes), 3, RoundingMode.HALF_UP));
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
}
