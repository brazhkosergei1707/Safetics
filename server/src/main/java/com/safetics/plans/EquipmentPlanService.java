package com.safetics.plans;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.safetics.core.audit.AuditService;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;
import com.safetics.plans.PlanDtos.PlanFact;
import com.safetics.plans.PlanDtos.PlanItemRequest;
import com.safetics.plans.PlanDtos.PlanItemView;
import com.safetics.plans.PlanDtos.PlanPeriod;
import com.safetics.plans.PlanDtos.PlanRig;
import com.safetics.plans.PlanDtos.PlanSaveResult;
import com.safetics.plans.PlanDtos.PlanView;
import com.safetics.plans.PlanDtos.PlanWarning;
import com.safetics.plans.PlanDtos.UnplannedService;
import com.safetics.projects.ProjectDtos.ProjectView;
import com.safetics.projects.ProjectRoles;
import com.safetics.projects.ProjectService;
import com.safetics.services.ServiceWorkflow;

/**
 * План обладнання (календар проєкту, 2026-12-11).
 *
 * <ul>
 *   <li>План — «послуга → основне обладнання, дати з / по» з точністю до дня; кілька планів на ту саму
 *       бурову в один день можливі, перетин — попередження.</li>
 *   <li>Бачать усі з plan.view на видимому проєкті (замовник — ні); планують plan.edit (менеджер,
 *       ГМ, керівник, адмін) і супервайзер проєкту за посадою.</li>
 *   <li>Планові дати послуги (і її головної задачі) — найраніший початок і найпізніший кінець її
 *       планів; без планів дати лишаються як є.</li>
 *   <li>Факт — з рапортів змін проєкту (будь-якого статусу) від імені системи: бурильник бачить лише
 *       зміни своєї бригади.</li>
 * </ul>
 */
@Service
public class EquipmentPlanService {

    /** Найдовший період календаря за один запит. */
    static final int MAX_DAYS = 93;

    private static final Set<String> OPEN_SERVICE = Set.of("planned", "in_progress");

    private static final String SELECT = """
            select ep.id, ep.asset_id, a.code as asset_code, ep.service_id, sv.code as service_code,
                   sv.name as service_name, sv.status as service_status, ep.start_date, ep.end_date, ep.note, ep.version
            from equipment_plan ep
                     join asset a on a.id = ep.asset_id
                     join service sv on sv.id = ep.service_id
            """;

    private final JdbcClient db;
    private final ProjectService projects;
    private final ProjectRoles roles;
    private final ServiceWorkflow services;
    private final AuditService audit;

    public EquipmentPlanService(JdbcClient db, ProjectService projects, ProjectRoles roles, ServiceWorkflow services,
                                AuditService audit) {
        this.db = db;
        this.projects = projects;
        this.roles = roles;
        this.services = services;
        this.audit = audit;
    }

    // ---------------------------------------------------------------- читання

    @Transactional
    public PlanView view(UUID projectId, LocalDate from, LocalDate to) {
        ProjectView project = projects.get(projectId);
        requireView();
        if (to.isBefore(from)) {
            throw ApiException.validation("to", "before_start");
        }
        if (ChronoUnit.DAYS.between(from, to) >= MAX_DAYS) {
            throw ApiException.validation("to", "too_long");
        }
        boolean canEdit = "active".equals(project.status()) && canEdit(project);
        // Від імені системи: виконавець бачить лише обладнання, на якому працює, і зміни своєї бригади
        return asSystem(() -> {
            List<PlanItemView> items = db.sql(SELECT + """
                             where ep.project_id = ? and ep.start_date <= ? and ep.end_date >= ?
                             order by a.code, ep.start_date, sv.code
                            """)
                    .params(projectId, to, from).query(this::map).list();
            return new PlanView(from, to, rigs(projectId, from, to, items), items, facts(projectId, from, to),
                    unplanned(projectId), canEdit);
        });
    }

    private List<PlanRig> rigs(UUID projectId, LocalDate from, LocalDate to, List<PlanItemView> items) {
        Map<UUID, String[]> names = new LinkedHashMap<>();
        Map<UUID, List<PlanPeriod>> periods = new LinkedHashMap<>();
        db.sql("""
                        select a.id, a.code, a.name, ea.start_date, ea.end_date
                        from equipment_assignment ea
                                 join asset a on a.id = ea.asset_id
                                 join asset_type at on at.id = a.asset_type_id
                        where ea.project_id = ? and at.category = 'primary'
                          and ea.start_date <= ? and (ea.end_date is null or ea.end_date >= ?)
                        order by a.code, ea.start_date
                        """)
                .params(projectId, to, from)
                .query((rs, n) -> {
                    UUID id = rs.getObject("id", UUID.class);
                    names.putIfAbsent(id, new String[] {rs.getString("code"), rs.getString("name")});
                    periods.computeIfAbsent(id, k -> new ArrayList<>()).add(new PlanPeriod(
                            rs.getObject("start_date", LocalDate.class), rs.getObject("end_date", LocalDate.class)));
                    return null;
                })
                .list();
        // Обладнання з планом, але вже без призначення в періоді
        for (PlanItemView item : items) {
            if (!names.containsKey(item.assetId())) {
                names.put(item.assetId(), new String[] {item.assetCode(), null});
                periods.put(item.assetId(), new ArrayList<>());
            }
        }
        List<PlanRig> rigs = new ArrayList<>();
        names.forEach((id, n) -> rigs.add(new PlanRig(id, n[0], n[1], periods.get(id))));
        rigs.sort((a, b) -> a.assetCode().compareToIgnoreCase(b.assetCode()));
        return rigs;
    }

    private List<PlanFact> facts(UUID projectId, LocalDate from, LocalDate to) {
        record Key(UUID asset, LocalDate date, UUID service) {
        }
        Map<Key, Object[]> facts = new LinkedHashMap<>();
        db.sql("""
                        select s.asset_id, s.shift_date, sv.id as service_id, sv.code,
                               sum(t.end_minute - t.start_minute) as minutes
                        from shift_report_time t
                                 join shift_report r on r.id = t.report_id
                                 join work_shift s on s.id = r.shift_id
                                 join task tk on tk.id = t.task_id
                                 join service sv on sv.id = tk.service_id
                        where s.project_id = ? and s.shift_date between ? and ?
                        group by s.asset_id, s.shift_date, sv.id, sv.code
                        """)
                .params(projectId, from, to)
                .query((rs, n) -> facts.put(new Key(rs.getObject("asset_id", UUID.class),
                                rs.getObject("shift_date", LocalDate.class), rs.getObject("service_id", UUID.class)),
                        new Object[] {rs.getString("code"), rs.getInt("minutes"), BigDecimal.ZERO}))
                .list();
        db.sql("""
                        select s.asset_id, s.shift_date, sv.id as service_id, sv.code,
                               sum(i.depth_to - i.depth_from) as meters
                        from shift_report_interval i
                                 join shift_report r on r.id = i.report_id
                                 join work_shift s on s.id = r.shift_id
                                 join service sv on sv.id = i.service_id
                        where s.project_id = ? and s.shift_date between ? and ?
                        group by s.asset_id, s.shift_date, sv.id, sv.code
                        """)
                .params(projectId, from, to)
                .query((rs, n) -> {
                    Key key = new Key(rs.getObject("asset_id", UUID.class), rs.getObject("shift_date", LocalDate.class),
                            rs.getObject("service_id", UUID.class));
                    String code = rs.getString("code");
                    Object[] value = facts.computeIfAbsent(key, k -> new Object[] {code, 0, BigDecimal.ZERO});
                    value[2] = rs.getBigDecimal("meters");
                    return null;
                })
                .list();
        List<PlanFact> result = new ArrayList<>();
        facts.forEach((key, value) -> result.add(new PlanFact(key.asset(), key.date(), key.service(), (String) value[0],
                (Integer) value[1], (BigDecimal) value[2])));
        result.sort((a, b) -> {
            int byDate = a.date().compareTo(b.date());
            return byDate != 0 ? byDate : a.serviceCode().compareToIgnoreCase(b.serviceCode());
        });
        return result;
    }

    private List<UnplannedService> unplanned(UUID projectId) {
        return db.sql("""
                        select sv.id, sv.code, sv.name, sv.status, sv.planned_start, sv.planned_end
                        from service sv
                        where sv.project_id = ? and sv.status in ('planned', 'in_progress')
                          and not exists (select 1 from equipment_plan ep where ep.service_id = sv.id)
                        order by sv.planned_start nulls last, sv.code
                        """)
                .param(projectId)
                .query((rs, n) -> new UnplannedService(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getString("name"), rs.getString("status"), rs.getObject("planned_start", LocalDate.class),
                        rs.getObject("planned_end", LocalDate.class)))
                .list();
    }

    /** Свердловини з плану бурової на дату (для підстановки в новий рапорт) — від імені системи. */
    public List<UUID> plannedServices(UUID assetId, LocalDate date) {
        return asSystem(() -> db.sql("""
                        select ep.service_id
                        from equipment_plan ep
                                 join service sv on sv.id = ep.service_id
                        where ep.asset_id = ? and ? between ep.start_date and ep.end_date
                          and sv.status in ('planned', 'in_progress')
                        order by ep.start_date, sv.code
                        """)
                .params(assetId, date).query(UUID.class).list());
    }

    // ---------------------------------------------------------------- зміни

    @Transactional
    public PlanSaveResult create(UUID projectId, PlanItemRequest request) {
        ProjectView project = editableProject(projectId);
        validate(project, request);
        UUID id = db.sql("""
                        insert into equipment_plan (company_id, project_id, asset_id, service_id, start_date, end_date, note,
                                                    created_by)
                        values (?, ?, ?, ?, ?, ?, ?, ?)
                        returning id
                        """)
                .params(TenantContext.requireCompanyId(), projectId, request.assetId(), request.serviceId(),
                        request.startDate(), request.endDate(), blankToNull(request.note()), currentUserId())
                .query(UUID.class).single();
        PlanItemView item = get(id);
        audit.record("equipment_plan", id, "create", Map.of("asset", item.assetCode(), "service", item.serviceCode(),
                "startDate", item.startDate(), "endDate", item.endDate()));
        syncServiceDates(request.serviceId());
        return new PlanSaveResult(get(id), warnings(item));
    }

    @Transactional
    public PlanSaveResult update(UUID id, PlanItemRequest request) {
        PlanItemView existing = get(id);
        ProjectView project = editableProject(projectOf(id));
        if (request.version() == null || request.version() != existing.version()) {
            throw ApiException.conflict("stale_version");
        }
        validate(project, request);
        int updated = db.sql("""
                        update equipment_plan
                        set asset_id = ?, service_id = ?, start_date = ?, end_date = ?, note = ?, version = version + 1,
                            updated_at = now()
                        where id = ? and version = ?
                        """)
                .params(request.assetId(), request.serviceId(), request.startDate(), request.endDate(),
                        blankToNull(request.note()), id, request.version())
                .update();
        if (updated == 0) {
            throw ApiException.conflict("stale_version");
        }
        PlanItemView item = get(id);
        Map<String, Object> changes = new LinkedHashMap<>();
        compare(changes, "asset", existing.assetCode(), item.assetCode());
        compare(changes, "service", existing.serviceCode(), item.serviceCode());
        compare(changes, "startDate", existing.startDate(), item.startDate());
        compare(changes, "endDate", existing.endDate(), item.endDate());
        compare(changes, "note", existing.note(), item.note());
        if (!changes.isEmpty()) {
            audit.record("equipment_plan", id, "update", changes);
        }
        syncServiceDates(item.serviceId());
        if (!existing.serviceId().equals(item.serviceId())) {
            syncServiceDates(existing.serviceId());
        }
        return new PlanSaveResult(get(id), warnings(item));
    }

    @Transactional
    public void delete(UUID id) {
        PlanItemView existing = get(id);
        editableProject(projectOf(id));
        db.sql("delete from equipment_plan where id = ?").param(id).update();
        audit.record("equipment_plan", id, "delete", Map.of("asset", existing.assetCode(),
                "service", existing.serviceCode(), "startDate", existing.startDate(), "endDate", existing.endDate()));
        syncServiceDates(existing.serviceId());
    }

    // ---------------------------------------------------------------- допоміжне

    /** План видимого проєкту (інакше 404); читається від імені системи — обладнання може бути не видне. */
    private PlanItemView get(UUID id) {
        requireView();
        projects.find(projectOf(id)).orElseThrow(ApiException::notFound);
        return asSystem(() -> db.sql(SELECT + " where ep.id = ?").param(id).query(this::map).optional())
                .orElseThrow(ApiException::notFound);
    }

    private UUID projectOf(UUID planId) {
        return asSystem(() -> db.sql("select project_id from equipment_plan where id = ?").param(planId)
                .query(UUID.class).optional()).orElseThrow(ApiException::notFound);
    }

    private ProjectView editableProject(UUID projectId) {
        ProjectView project = projects.get(projectId);
        requireView();
        if (!canEdit(project)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "forbidden", Map.of());
        }
        if ("closed".equals(project.status())) {
            throw ApiException.conflict("project_closed");
        }
        return project;
    }

    private boolean canEdit(ProjectView project) {
        return authorities().contains("plan.edit") || roles.isSupervisor(project);
    }

    private static void requireView() {
        if (!authorities().contains("plan.view")) {
            throw new ApiException(HttpStatus.FORBIDDEN, "forbidden", Map.of());
        }
    }

    private void validate(ProjectView project, PlanItemRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (request.endDate().isBefore(request.startDate())) {
            errors.put("endDate", "before_start");
        } else {
            if (request.startDate().isBefore(project.startDate())) {
                errors.put("startDate", "outside_project");
            }
            if (project.endDate() != null && request.endDate().isAfter(project.endDate())) {
                errors.put("endDate", "outside_project");
            }
        }
        Optional<String> status = db.sql("select status from service where id = ? and project_id = ?")
                .params(request.serviceId(), project.id()).query(String.class).optional();
        if (status.isEmpty()) {
            errors.put("serviceId", "not_found");
        } else if (!OPEN_SERVICE.contains(status.get())) {
            errors.put("serviceId", "service_closed");
        }
        if (!errors.containsKey("endDate")) {
            // Основне обладнання, призначене на проєкт на всі дні плану (одне призначення)
            boolean assigned = asSystem(() -> db.sql("""
                            select exists (
                                select 1
                                from equipment_assignment ea
                                         join asset a on a.id = ea.asset_id
                                         join asset_type at on at.id = a.asset_type_id
                                where ea.asset_id = ? and ea.project_id = ? and at.category = 'primary'
                                  and ea.start_date <= ? and (ea.end_date is null or ea.end_date >= ?))
                            """)
                    .params(request.assetId(), project.id(), request.startDate(), request.endDate())
                    .query(Boolean.class).single());
            if (!assigned) {
                errors.put("assetId", "not_assigned");
            }
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
    }

    private List<PlanWarning> warnings(PlanItemView item) {
        return asSystem(() -> db.sql("""
                        select ep.id, sv.code, ep.start_date, ep.end_date
                        from equipment_plan ep
                                 join service sv on sv.id = ep.service_id
                        where ep.asset_id = ? and ep.id <> ? and ep.start_date <= ? and ep.end_date >= ?
                        order by ep.start_date
                        """)
                .params(item.assetId(), item.id(), item.endDate(), item.startDate())
                .query((rs, n) -> new PlanWarning("overlap", rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getObject("start_date", LocalDate.class), rs.getObject("end_date", LocalDate.class)))
                .list());
    }

    /** Планові дати послуги = найраніший початок і найпізніший кінець її планів. */
    private void syncServiceDates(UUID serviceId) {
        record Range(LocalDate start, LocalDate end) {
        }
        Range range = asSystem(() -> db.sql("""
                        select min(start_date) as s, max(end_date) as e from equipment_plan where service_id = ?
                        """)
                .param(serviceId)
                .query((rs, n) -> new Range(rs.getObject("s", LocalDate.class), rs.getObject("e", LocalDate.class)))
                .single());
        if (range.start() != null) {
            services.applyPlanDates(serviceId, range.start(), range.end());
        }
    }

    private PlanItemView map(ResultSet rs, int rowNum) throws SQLException {
        return new PlanItemView(
                rs.getObject("id", UUID.class),
                rs.getObject("asset_id", UUID.class),
                rs.getString("asset_code"),
                rs.getObject("service_id", UUID.class),
                rs.getString("service_code"),
                rs.getString("service_name"),
                rs.getString("service_status"),
                rs.getObject("start_date", LocalDate.class),
                rs.getObject("end_date", LocalDate.class),
                rs.getString("note"),
                rs.getInt("version"));
    }

    private static void compare(Map<String, Object> changes, String key, Object before, Object after) {
        if (before == null ? after != null : !before.equals(after)) {
            Map<String, Object> change = new LinkedHashMap<>();
            change.put("from", before);
            change.put("to", after);
            changes.put(key, change);
        }
    }

    private static Set<String> authorities() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            return Set.of();
        }
        Set<String> result = new java.util.HashSet<>();
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            result.add(authority.getAuthority());
        }
        return result;
    }

    private static UUID currentUserId() {
        return TenantContext.current().map(TenantContext.Tenant::userId).orElse(null);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** Від імені системи (app.system у межах транзакції), попереднє значення відновлюється. */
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
