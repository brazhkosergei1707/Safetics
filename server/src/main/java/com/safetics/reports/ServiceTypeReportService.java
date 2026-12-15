package com.safetics.reports;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.safetics.assets.FieldDefinition;
import com.safetics.core.export.TableExport;
import com.safetics.core.web.ApiException;
import com.safetics.reports.ServiceTypeReportDtos.ServiceTypeReportView;
import com.safetics.reports.ServiceTypeReportDtos.ServiceTypeRow;
import com.safetics.reports.SummaryDtos.CodeMinutes;
import com.safetics.reports.SummaryDtos.UnitQuantity;
import com.safetics.reports.SummaryDtos.VolumeBreakdown;
import com.safetics.services.ServiceDtos.ServiceProgress;
import com.safetics.services.ServiceDtos.ServiceTypeView;
import com.safetics.services.ServiceTypeService;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Звіт «За типами послуг» і його експорт. Дані — рапорти змін за датою зміни (подані; чернетки — за
 * перемикачем), як у зведеному звіті по обладнанню: час рядків на задачах послуг, обсяги рядків журналу й
 * секції «Обсяги», послуги, завершені в періоді. Різні одиниці не додаються: обсяг — в одиниці типу,
 * решта — «інші обсяги» в одиниці коду. Портал — проєкти свого замовника, лише оплачувані години.
 */
@Service
public class ServiceTypeReportService {

    private static final int MAX_YEARS = 2;
    private static final BigDecimal SIXTY = BigDecimal.valueOf(60);
    private static final TypeReference<Map<String, String>> NAME = new TypeReference<>() {
    };
    private static final TypeReference<Map<String, Object>> VALUES = new TypeReference<>() {
    };

    /** Послуга за період: час, обсяги, завершення. */
    private static final class Acc {
        final UUID serviceId;
        boolean worked;
        boolean completed;
        long billable;
        long nonBillable;
        /** Обсяг розмірності типу — у базовій одиниці */
        BigDecimal typeBase = BigDecimal.ZERO;
        /** Хвилини рядків з обсягом розмірності типу */
        long volumeMinutes;
        /** Інші обсяги: одиниця коду → база */
        final Map<String, BigDecimal> other = new TreeMap<>();
        final Map<String, CodeMinutes> codes = new TreeMap<>();
        final Map<String, VolumeBreakdown> breakdown = new LinkedHashMap<>();

        Acc(UUID serviceId) {
            this.serviceId = serviceId;
        }
    }

    /** Послуга: дані для групування й експорту. */
    private record Info(UUID id, String code, String name, UUID typeId, UUID customerId, String customerName,
                        String projectCode, String status, LocalDate plannedStart, LocalDate plannedEnd,
                        OffsetDateTime actualStart, OffsetDateTime actualEnd, Map<String, Object> attributes) {
    }

    private record Query(LocalDate from, LocalDate to, UUID projectId, UUID customerId, boolean includeDrafts) {
    }

    /** Розрахунок: послуги з роботою чи завершенням у періоді (вже з фільтром замовника). */
    private record Data(Map<UUID, Acc> accs, Map<UUID, Info> infos, Map<UUID, ServiceTypeView> types, boolean portal,
                        boolean includeDrafts) {
    }

    private final JdbcClient db;
    private final JsonMapper json;
    private final ServiceTypeService serviceTypes;
    private final VolumeService volumes;

    public ServiceTypeReportService(JdbcClient db, JsonMapper json, ServiceTypeService serviceTypes, VolumeService volumes) {
        this.db = db;
        this.json = json;
        this.serviceTypes = serviceTypes;
        this.volumes = volumes;
    }

    @Transactional
    public ServiceTypeReportView report(LocalDate from, LocalDate to, UUID projectId, UUID customerId, boolean byCustomer,
                                        boolean includeDrafts) {
        Data data = load(new Query(from, to, projectId, customerId, includeDrafts));
        return new ServiceTypeReportView(from, to, data.includeDrafts(), byCustomer, rows(data, byCustomer));
    }

    /** Зведення всіх типів за період: CSV / XLSX. */
    @Transactional
    public TableExport.File exportSummary(LocalDate from, LocalDate to, UUID projectId, UUID customerId, boolean byCustomer,
                                          boolean includeDrafts, String format, String lang) {
        Data data = load(new Query(from, to, projectId, customerId, includeDrafts));
        List<ServiceTypeRow> rows = rows(data, byCustomer);
        TreeSet<String> otherUnits = new TreeSet<>();
        rows.forEach(r -> r.otherVolumes().forEach(v -> otherUnits.add(v.unit())));
        boolean uk = !"en".equals(lang);
        List<String> header = new ArrayList<>();
        if (byCustomer) {
            header.add(uk ? "Замовник" : "Customer");
        }
        header.addAll(List.of(uk ? "Тип послуги" : "Service type", uk ? "Одиниця" : "Unit", uk ? "Обсяг" : "Volume"));
        otherUnits.forEach(u -> header.add((uk ? "Інший обсяг, " : "Other volume, ") + unitLabel(u, uk)));
        header.add(uk ? "Оплачувані, год" : "Billable, h");
        if (!data.portal()) {
            header.add(uk ? "Неоплачувані, год" : "Non-billable, h");
        }
        header.addAll(List.of(uk ? "Продуктивність" : "Productivity", uk ? "Послуг з роботою" : "Services worked",
                uk ? "Завершено" : "Completed"));
        List<List<Object>> table = new ArrayList<>();
        for (ServiceTypeRow r : rows) {
            List<Object> row = new ArrayList<>();
            if (byCustomer) {
                row.add(nvl(r.customerName()));
            }
            row.add(label(r.serviceTypeName(), lang));
            row.add(unitLabel(r.unit(), uk));
            row.add(cell(r.volume()));
            Map<String, BigDecimal> other = r.otherVolumes().stream()
                    .collect(Collectors.toMap(UnitQuantity::unit, UnitQuantity::quantity));
            otherUnits.forEach(u -> row.add(cell(other.get(u))));
            row.add(hours(r.billableMinutes()));
            if (!data.portal()) {
                row.add(hours(r.nonBillableMinutes()));
            }
            row.add(cell(r.productivity()));
            row.add(BigDecimal.valueOf(r.servicesWorked()));
            row.add(BigDecimal.valueOf(r.servicesCompleted()));
            table.add(row);
        }
        return TableExport.file(new TableExport.Table(header, table), format,
                "safetics-service-types-" + from + "-" + to, uk ? "Типи послуг" : "Service types");
    }

    /** Деталі одного типу послуги: рядок — послуга з роботою чи завершенням у періоді; поля типу — колонки. */
    @Transactional
    public TableExport.File exportType(UUID serviceTypeId, LocalDate from, LocalDate to, UUID projectId, UUID customerId,
                                       boolean includeDrafts, String format, String lang) {
        Data data = load(new Query(from, to, projectId, customerId, includeDrafts));
        ServiceTypeView type = data.types().get(serviceTypeId);
        if (type == null) {
            throw ApiException.notFound();
        }
        boolean uk = !"en".equals(lang);
        boolean order = "order".equals(type.unit());
        boolean dimension = Units.dimension(type.unit()).isPresent();
        List<Acc> list = data.accs().values().stream()
                .filter(a -> serviceTypeId.equals(data.infos().get(a.serviceId).typeId()))
                .sorted(Comparator.comparing(a -> data.infos().get(a.serviceId).code()))
                .toList();
        TreeSet<String> otherUnits = new TreeSet<>();
        list.forEach(a -> otherUnits.addAll(a.other.keySet()));
        String unit = unitLabel(type.unit(), uk);
        List<String> header = new ArrayList<>(List.of(uk ? "Код" : "Code", uk ? "Назва" : "Name",
                uk ? "Замовник" : "Customer", uk ? "Проєкт" : "Project", uk ? "Статус" : "Status",
                uk ? "План: початок" : "Planned start", uk ? "План: завершення" : "Planned end",
                uk ? "Факт: початок" : "Actual start", uk ? "Факт: завершення" : "Actual end",
                (uk ? "Обсяг за період, " : "Volume in period, ") + unit));
        if (dimension) {
            header.addAll(List.of((uk ? "Обсяг усього, " : "Volume total, ") + unit, (uk ? "Договір, " : "Contract, ") + unit,
                    uk ? "Виконано, %" : "Done, %"));
        }
        otherUnits.forEach(u -> header.add((uk ? "Інший обсяг, " : "Other volume, ") + unitLabel(u, uk)));
        header.add(uk ? "Оплачувані, год" : "Billable, h");
        if (!data.portal()) {
            header.add(uk ? "Неоплачувані, год" : "Non-billable, h");
        }
        header.add(uk ? "Продуктивність" : "Productivity");
        List<FieldDefinition> fields = type.fields();
        fields.forEach(f -> header.add(label(f.label(), lang)));
        List<List<Object>> table = new ArrayList<>();
        for (Acc a : list) {
            Info info = data.infos().get(a.serviceId);
            List<Object> row = new ArrayList<>(List.of(info.code(), nvl(info.name()), nvl(info.customerName()),
                    nvl(info.projectCode()), info.status(), date(info.plannedStart()), date(info.plannedEnd()),
                    date(info.actualStart() == null ? null : info.actualStart().toLocalDate()),
                    date(info.actualEnd() == null ? null : info.actualEnd().toLocalDate())));
            BigDecimal volume = order ? BigDecimal.valueOf(a.completed ? 1 : 0)
                    : "h".equals(type.unit()) ? hours(a.billable + a.nonBillable)
                    : dimension ? Units.plain(Units.fromBase(type.unit(), a.typeBase)) : null;
            row.add(cell(volume));
            if (dimension) {
                ServiceProgress progress = volumes.progress(a.serviceId);
                row.add(cell(progress.done()));
                row.add(cell(progress.contract()));
                row.add(cell(progress.percent()));
            }
            otherUnits.forEach(u -> row.add(cell(a.other.get(u) == null ? null : Units.plain(Units.fromBase(u, a.other.get(u))))));
            row.add(hours(a.billable));
            if (!data.portal()) {
                row.add(hours(a.nonBillable));
            }
            row.add(cell(productivity(type.unit(), volume, a)));
            for (FieldDefinition f : fields) {
                Object value = info.attributes().get(f.key());
                row.add(value == null ? "" : value instanceof Number n ? new BigDecimal(n.toString()) : value.toString());
            }
            table.add(row);
        }
        String name = label(type.name(), lang);
        return TableExport.file(new TableExport.Table(header, table), format,
                "safetics-" + type.code() + "-" + from + "-" + to, name.isBlank() ? type.code() : name);
    }

    // ---------------------------------------------------------------- розрахунок

    private Data load(Query q) {
        if (q.from().isAfter(q.to())) {
            throw ApiException.validation("from", "after_to");
        }
        if (q.from().plusYears(MAX_YEARS).isBefore(q.to())) {
            throw ApiException.validation("to", "too_large");
        }
        // Портал (без task.view): лише проєкти свого замовника (через RLS), далі — від імені системи
        boolean portal = !hasAuthority("task.view");
        boolean includeDrafts = q.includeDrafts() && !portal;
        String visible = "";
        if (portal) {
            List<UUID> projects = db.sql("select id from project").query(UUID.class).list();
            if (projects.isEmpty() || (q.projectId() != null && !projects.contains(q.projectId()))) {
                return new Data(Map.of(), Map.of(), Map.of(), true, false);
            }
            visible = projects.stream().map(id -> "'" + id + "'").collect(Collectors.joining(", "));
        }
        String filter = visible;
        return withSystem(portal, () -> compute(q, portal, includeDrafts, filter));
    }

    private Data compute(Query q, boolean portal, boolean includeDrafts, String visible) {
        String statuses = includeDrafts ? "('submitted', 'accepted', 'corrected', 'draft', 'returned')"
                : "('submitted', 'accepted', 'corrected')";
        String where = "s.shift_date between :from and :to"
                + (q.projectId() != null ? " and s.project_id = :project" : "")
                + (portal ? " and s.project_id in (" + visible + ")" : "");
        Map<UUID, Acc> accs = new LinkedHashMap<>();
        Map<UUID, ServiceTypeView> types = new LinkedHashMap<>();
        serviceTypes.list(true).forEach(t -> types.put(t.id(), t));

        // Час рядків журналу на задачах послуг
        spec("""
                select tk.service_id, ac.code, ac.name, ac.category, ac.billable, sum(t.end_minute - t.start_minute) as minutes
                from work_shift s
                         join shift_report r on r.shift_id = s.id
                         join shift_report_time t on t.report_id = r.id
                         join task tk on tk.id = t.task_id
                         join activity_code ac on ac.id = t.activity_code_id
                where %s and r.status in %s and tk.service_id is not null
                group by 1, 2, 3, 4, 5
                """.formatted(where, statuses), q)
                .query((rs, n) -> {
                    Acc acc = accs.computeIfAbsent(rs.getObject("service_id", UUID.class), Acc::new);
                    acc.worked = true;
                    long minutes = rs.getLong("minutes");
                    boolean billable = rs.getBoolean("billable");
                    if (billable) {
                        acc.billable += minutes;
                    } else {
                        acc.nonBillable += minutes;
                    }
                    String code = rs.getString("code");
                    CodeMinutes previous = acc.codes.get(code);
                    acc.codes.put(code, new CodeMinutes(code, json.readValue(rs.getString("name"), NAME), rs.getString("category"),
                            billable, minutes + (previous == null ? 0 : previous.minutes())));
                    return null;
                }).list();

        // Обсяги рядків журналу (інтервал, кількість, елементи) — у базовій одиниці коду
        spec("""
                select v.service_id, st.unit as service_unit, coalesce(ac.unit, 'm') as code_unit,
                       coalesce(ac.code, '') as activity_code, v.kind, v.fields, v.quantity,
                       coalesce(t.end_minute - t.start_minute, 0) as minutes
                from work_shift s
                         join shift_report r on r.shift_id = s.id
                         join shift_report_volume v on v.report_id = r.id
                         join service sv on sv.id = v.service_id
                         join service_type st on st.id = sv.service_type_id
                         left join shift_report_time t on t.id = v.time_id
                         left join activity_code ac on ac.id = t.activity_code_id
                where %s and r.status in %s
                """.formatted(where, statuses), q)
                .query((rs, n) -> {
                    Acc acc = accs.computeIfAbsent(rs.getObject("service_id", UUID.class), Acc::new);
                    acc.worked = true;
                    String serviceUnit = rs.getString("service_unit");
                    String codeUnit = rs.getString("code_unit");
                    BigDecimal base = rs.getBigDecimal("quantity");
                    if (Units.dimension(serviceUnit).isPresent() && Units.sameDimension(serviceUnit, codeUnit)) {
                        acc.typeBase = acc.typeBase.add(base);
                        acc.volumeMinutes += rs.getLong("minutes");
                    } else {
                        acc.other.merge(codeUnit, base, BigDecimal::add);
                    }
                    Map<String, String> fields = new TreeMap<>();
                    json.readValue(rs.getString("fields"), VALUES).forEach((key, value) -> {
                        if (value instanceof String || value instanceof Boolean) {
                            fields.put(key, value.toString());
                        }
                    });
                    String code = rs.getString("activity_code");
                    VolumeBreakdown line = new VolumeBreakdown(code, rs.getString("kind"), codeUnit, fields,
                            Units.fromBase(codeUnit, base));
                    String key = line.activityCode() + "|" + line.unit() + "|" + line.fields();
                    acc.breakdown.merge(key, line, (a, b) -> new VolumeBreakdown(a.activityCode(), a.kind(), a.unit(), a.fields(),
                            a.quantity().add(b.quantity())));
                    return null;
                }).list();

        // Секція «Обсяги» (старі рапорти) — в одиниці типу послуги
        spec("""
                select q.service_id, st.unit, sum(q.quantity) as quantity
                from work_shift s
                         join shift_report r on r.shift_id = s.id
                         join shift_report_quantity q on q.report_id = r.id
                         join service sv on sv.id = q.service_id
                         join service_type st on st.id = sv.service_type_id
                where %s and r.status in %s
                group by 1, 2
                """.formatted(where, statuses), q)
                .query((rs, n) -> {
                    Acc acc = accs.computeIfAbsent(rs.getObject("service_id", UUID.class), Acc::new);
                    acc.worked = true;
                    String unit = rs.getString("unit");
                    if (Units.dimension(unit).isPresent()) {
                        acc.typeBase = acc.typeBase.add(Units.toBase(unit, rs.getBigDecimal("quantity")));
                    }
                    return null;
                }).list();

        // Послуги, завершені в періоді (дата — у поясі проєкту)
        db.sql("""
                        select sv.id
                        from service sv join project p on p.id = sv.project_id
                        where sv.status = 'completed' and sv.actual_end is not null
                          and (sv.actual_end at time zone p.time_zone)::date between :from and :to%s%s
                        """.formatted(q.projectId() != null ? " and sv.project_id = :project" : "",
                        portal ? " and sv.project_id in (" + visible + ")" : ""))
                .param("from", q.from()).param("to", q.to())
                .params(q.projectId() != null ? Map.of("project", q.projectId()) : Map.of())
                .query((rs, n) -> {
                    accs.computeIfAbsent(rs.getObject("id", UUID.class), Acc::new).completed = true;
                    return null;
                }).list();

        // Дані послуг; фільтр за замовником (послуги або проєкту)
        Map<UUID, Info> infos = new LinkedHashMap<>();
        if (!accs.isEmpty()) {
            db.sql("""
                            select sv.id, sv.code, sv.name, sv.service_type_id, coalesce(sv.customer_id, p.customer_id) as customer_id,
                                   cu.name as customer_name, p.code as project_code, sv.status, sv.planned_start, sv.planned_end,
                                   sv.actual_start, sv.actual_end, sv.attributes
                            from service sv
                                     join project p on p.id = sv.project_id
                                     left join customer cu on cu.id = coalesce(sv.customer_id, p.customer_id)
                            where sv.id in (:ids)
                            """)
                    .param("ids", List.copyOf(accs.keySet()))
                    .query((rs, n) -> {
                        Info info = new Info(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                                rs.getObject("service_type_id", UUID.class), rs.getObject("customer_id", UUID.class),
                                rs.getString("customer_name"), rs.getString("project_code"), rs.getString("status"),
                                rs.getObject("planned_start", LocalDate.class), rs.getObject("planned_end", LocalDate.class),
                                rs.getObject("actual_start", OffsetDateTime.class), rs.getObject("actual_end", OffsetDateTime.class),
                                json.readValue(rs.getString("attributes"), VALUES));
                        infos.put(info.id(), info);
                        return null;
                    }).list();
        }
        accs.keySet().removeIf(id -> !infos.containsKey(id)
                || (q.customerId() != null && !q.customerId().equals(infos.get(id).customerId())));
        if (portal) {
            // Замовнику — лише оплачуване
            for (Acc acc : accs.values()) {
                acc.nonBillable = 0;
                acc.codes.values().removeIf(c -> !c.billable());
            }
        }
        return new Data(accs, infos, types, portal, includeDrafts);
    }

    /** Рядки звіту: тип (або замовник × тип). */
    private List<ServiceTypeRow> rows(Data data, boolean byCustomer) {
        Map<String, List<Acc>> groups = new LinkedHashMap<>();
        for (Acc acc : data.accs().values()) {
            Info info = data.infos().get(acc.serviceId);
            String key = (byCustomer ? Objects.toString(info.customerId(), "") : "") + "|" + info.typeId();
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(acc);
        }
        List<ServiceTypeRow> rows = new ArrayList<>();
        for (List<Acc> group : groups.values()) {
            Info first = data.infos().get(group.getFirst().serviceId);
            ServiceTypeView type = data.types().get(first.typeId());
            if (type == null) {
                continue;
            }
            String unit = type.unit();
            long billable = 0;
            long nonBillable = 0;
            long volumeMinutes = 0;
            long worked = 0;
            long completed = 0;
            BigDecimal typeBase = BigDecimal.ZERO;
            Map<String, BigDecimal> other = new TreeMap<>();
            Map<String, CodeMinutes> codes = new TreeMap<>();
            Map<String, VolumeBreakdown> breakdown = new LinkedHashMap<>();
            for (Acc a : group) {
                billable += a.billable;
                nonBillable += a.nonBillable;
                volumeMinutes += a.volumeMinutes;
                worked += a.worked ? 1 : 0;
                completed += a.completed ? 1 : 0;
                typeBase = typeBase.add(a.typeBase);
                a.other.forEach((u, base) -> other.merge(u, base, BigDecimal::add));
                a.codes.forEach((code, c) -> codes.merge(code, c, (x, y) -> new CodeMinutes(x.code(), x.name(), x.category(),
                        x.billable(), x.minutes() + y.minutes())));
                a.breakdown.forEach((k, line) -> breakdown.merge(k, line, (x, y) -> new VolumeBreakdown(x.activityCode(),
                        x.kind(), x.unit(), x.fields(), x.quantity().add(y.quantity()))));
            }
            BigDecimal volume;
            BigDecimal productivity;
            if ("order".equals(unit)) {
                volume = BigDecimal.valueOf(completed);
                productivity = completed == 0 ? null
                        : Units.plain(BigDecimal.valueOf(billable + nonBillable).divide(SIXTY.multiply(BigDecimal.valueOf(completed)),
                        2, RoundingMode.HALF_UP));
            } else if ("h".equals(unit)) {
                volume = hours(billable + nonBillable);
                productivity = null;
            } else if (Units.dimension(unit).isPresent()) {
                volume = Units.plain(Units.fromBase(unit, typeBase));
                productivity = VolumeService.productivity(volume, volumeMinutes);
            } else {
                volume = null;
                productivity = null;
            }
            List<UnitQuantity> otherVolumes = other.entrySet().stream()
                    .map(e -> new UnitQuantity(e.getKey(), Units.plain(Units.fromBase(e.getKey(), e.getValue())))).toList();
            rows.add(new ServiceTypeRow(type.id(), type.code(), type.name(), unit, byCustomer ? first.customerId() : null,
                    byCustomer ? first.customerName() : null, volume, otherVolumes, billable, nonBillable, productivity,
                    worked, completed, List.copyOf(codes.values()), List.copyOf(breakdown.values())));
        }
        rows.sort(Comparator.comparing((ServiceTypeRow r) -> Objects.toString(r.customerName(), ""))
                .thenComparing(r -> label(r.serviceTypeName(), "uk")));
        return rows;
    }

    private static BigDecimal productivity(String unit, BigDecimal volume, Acc a) {
        if ("order".equals(unit)) {
            return a.completed ? hours(a.billable + a.nonBillable) : null;
        }
        return Units.dimension(unit).isPresent() ? VolumeService.productivity(volume, a.volumeMinutes) : null;
    }

    // ---------------------------------------------------------------- допоміжне

    private JdbcClient.StatementSpec spec(String sql, Query q) {
        JdbcClient.StatementSpec spec = db.sql(sql).param("from", q.from()).param("to", q.to());
        return q.projectId() != null ? spec.param("project", q.projectId()) : spec;
    }

    private <T> T withSystem(boolean on, Supplier<T> action) {
        if (!on) {
            return action.get();
        }
        String previous = db.sql("select coalesce(current_setting('app.system', true), '')").query(String.class).single();
        db.sql("select set_config('app.system', 'on', true)").query(String.class).single();
        try {
            return action.get();
        } finally {
            db.sql("select set_config('app.system', ?, true)").param(previous).query(String.class).single();
        }
    }

    private static boolean hasAuthority(String code) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            return false;
        }
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            if (code.equals(authority.getAuthority())) {
                return true;
            }
        }
        return false;
    }

    private static BigDecimal hours(long minutes) {
        return Units.plain(BigDecimal.valueOf(minutes).divide(SIXTY, 2, RoundingMode.HALF_UP));
    }

    private static Object cell(BigDecimal value) {
        return value == null ? "" : value;
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }

    private static String date(LocalDate value) {
        return value == null ? "" : value.toString();
    }

    static String label(Map<String, String> label, String lang) {
        if (label == null || label.isEmpty()) {
            return "";
        }
        String value = label.get(lang);
        if (value == null || value.isBlank()) {
            value = label.getOrDefault("uk", label.get("en"));
        }
        return value == null ? label.values().iterator().next() : value;
    }

    private static final Map<String, String[]> UNITS = Map.of(
            "m", new String[] {"м", "m"}, "m2", new String[] {"м²", "m²"}, "ha", new String[] {"га", "ha"},
            "l", new String[] {"л", "l"}, "m3", new String[] {"м³", "m³"}, "gal", new String[] {"галон", "gal"},
            "pcs", new String[] {"шт", "pcs"}, "order", new String[] {"замовлення", "orders"}, "h", new String[] {"год", "h"});

    private static String unitLabel(String unit, boolean uk) {
        if (unit == null) {
            return "";
        }
        String[] names = UNITS.get(unit);
        return names == null ? unit : names[uk ? 0 : 1];
    }
}
