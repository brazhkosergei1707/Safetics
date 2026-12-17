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
import com.safetics.plans.PlanDtos.PeoplePlanView;
import com.safetics.plans.PlanDtos.PlanCrewFact;
import com.safetics.plans.PlanDtos.PlanFact;
import com.safetics.plans.PlanDtos.PlanPerson;
import com.safetics.plans.PlanDtos.PlanPersonTask;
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
import com.safetics.tasks.TaskWorkflow;

/**
 * План обладнання (календар проєкту, 2026-12-11). Смуга календаря — задача послуги з обладнанням і
 * датами (з V32 окремої таблиці планів немає): зміна задачі — зміна смуги, і навпаки.
 *
 * <ul>
 *   <li>План — «послуга → основне обладнання, дати з / по» з точністю до дня; кілька смуг на ту саму
 *       бурову в один день можливі, перетин — попередження.</li>
 *   <li>«Запланувати» послугу: головна задача без обладнання отримує обладнання й дати, інакше — нова
 *       задача того ж типу; видалити смугу — прибрати обладнання з задачі.</li>
 *   <li>Бачать усі з plan.view на видимому проєкті (замовник — ні); планують plan.edit (менеджер,
 *       ГМ, керівник, адмін) і супервайзер проєкту за посадою.</li>
 *   <li>Планові дати послуги — найраніший початок і найпізніший кінець її задач з обладнанням
 *       ({@link TaskWorkflow#syncServicePlanDates}).</li>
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
            select t.id, t.number, t.title, t.status_category, t.asset_id, a.code as asset_code, t.service_id,
                   sv.code as service_code, sv.name as service_name, sv.status as service_status,
                   t.planned_start as start_date, coalesce(t.planned_end, t.planned_start) as end_date,
                   t.description as note, t.version
            from task t
                     join asset a on a.id = t.asset_id
                     join service sv on sv.id = t.service_id
            where t.asset_id is not null
            """;

    private final JdbcClient db;
    private final ProjectService projects;
    private final ProjectRoles roles;
    private final TaskWorkflow tasks;
    private final AuditService audit;
    private final tools.jackson.databind.json.JsonMapper json;

    public EquipmentPlanService(JdbcClient db, ProjectService projects, ProjectRoles roles, TaskWorkflow tasks,
                                AuditService audit, tools.jackson.databind.json.JsonMapper json) {
        this.json = json;
        this.db = db;
        this.projects = projects;
        this.roles = roles;
        this.tasks = tasks;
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
                             and t.project_id = ? and t.planned_start <= ? and coalesce(t.planned_end, t.planned_start) >= ?
                             order by a.code, t.planned_start, sv.code
                            """)
                    .params(projectId, to, from).query(this::map).list();
            return new PlanView(from, to, rigs(projectId, from, to, items), items, facts(projectId, from, to),
                    unplanned(projectId), canEdit);
        });
    }

    /**
     * Календар персоналу: люди, призначені на проєкт у періоді, їхні задачі (виконавець — вхід людини,
     * планові дати перетинають період; задачі змін позначені) і участь у бригадах змін. Від імені системи:
     * бурильник бачить усю бригаду проєкту, а не лише себе.
     */
    @Transactional
    public PeoplePlanView people(UUID projectId, LocalDate from, LocalDate to) {
        ProjectView project = projects.get(projectId);
        requireView();
        if (to.isBefore(from)) {
            throw ApiException.validation("to", "before_start");
        }
        if (ChronoUnit.DAYS.between(from, to) >= MAX_DAYS) {
            throw ApiException.validation("to", "too_long");
        }
        boolean canCreate = "active".equals(project.status())
                && (authorities().contains("project.manage") || roles.isSupervisor(project));
        LocalDate today = projects.today(project);
        return asSystem(() -> {
            Map<UUID, Object[]> people = new LinkedHashMap<>();
            Map<UUID, List<PlanPeriod>> periods = new LinkedHashMap<>();
            db.sql("""
                            select p.id, p.full_name, case when user_can_login(p.user_id) then p.user_id end as user_id,
                                   pos.id as position_id, pos.name as position_name,
                                   pa.start_date, pa.end_date
                            from personnel_assignment pa
                                     join personnel p on p.id = pa.personnel_id
                                     join position pos on pos.id = pa.position_id
                            where pa.project_id = ? and pa.start_date <= ? and (pa.end_date is null or pa.end_date >= ?)
                            order by p.full_name, pa.start_date
                            """)
                    .params(projectId, to, from)
                    .query((rs, n) -> {
                        UUID id = rs.getObject("id", UUID.class);
                        // Посада — з останнього призначення в періоді
                        people.put(id, new Object[] {rs.getString("full_name"), rs.getObject("user_id", UUID.class),
                                rs.getObject("position_id", UUID.class), rs.getString("position_name")});
                        periods.computeIfAbsent(id, k -> new ArrayList<>()).add(new PlanPeriod(
                                rs.getObject("start_date", LocalDate.class), rs.getObject("end_date", LocalDate.class)));
                        return null;
                    })
                    .list();
            List<PlanPerson> rows = new ArrayList<>();
            Map<UUID, UUID> personByUser = new LinkedHashMap<>();
            people.forEach((id, v) -> {
                rows.add(new PlanPerson(id, (String) v[0], (UUID) v[1], (UUID) v[2], labels((String) v[3]), periods.get(id)));
                if (v[1] != null) {
                    personByUser.put((UUID) v[1], id);
                }
            });
            List<PlanPersonTask> tasks = personByUser.isEmpty() ? List.of() : db.sql("""
                            select t.id, t.number, t.title, tt.code as type_code, t.status, t.status_category, t.assignee_id,
                                   t.planned_start, coalesce(t.planned_end, t.planned_start) as end_date,
                                   t.work_shift_id is not null as shift_task
                            from task t join task_type tt on tt.id = t.task_type_id
                            where t.project_id = ? and t.assignee_id is not null and t.planned_start is not null
                              and t.planned_start <= ? and coalesce(t.planned_end, t.planned_start) >= ?
                            order by t.planned_start, t.number
                            """)
                    .params(projectId, to, from)
                    .query((rs, n) -> {
                        UUID person = personByUser.get(rs.getObject("assignee_id", UUID.class));
                        if (person == null) {
                            return null;
                        }
                        LocalDate end = rs.getObject("end_date", LocalDate.class);
                        String category = rs.getString("status_category");
                        boolean open = Set.of("new", "active", "review").contains(category);
                        return new PlanPersonTask(rs.getObject("id", UUID.class), rs.getLong("number"), rs.getString("title"),
                                rs.getString("type_code"), rs.getString("status"), category, person,
                                rs.getObject("planned_start", LocalDate.class), end, rs.getBoolean("shift_task"),
                                open && end.isBefore(today));
                    })
                    .list().stream().filter(java.util.Objects::nonNull).toList();
            List<PlanCrewFact> crew = db.sql("""
                            select c.personnel_id, s.shift_date, s.id as shift_id, a.code as asset_code, s.shift_name,
                                   c.minutes, c.is_lead
                            from work_shift_crew c
                                     join work_shift s on s.id = c.shift_id
                                     join asset a on a.id = s.asset_id
                            where s.project_id = ? and s.shift_date between ? and ?
                            order by s.shift_date, s.starts_at
                            """)
                    .params(projectId, from, to)
                    .query((rs, n) -> new PlanCrewFact(rs.getObject("personnel_id", UUID.class),
                            rs.getObject("shift_date", LocalDate.class), rs.getObject("shift_id", UUID.class),
                            rs.getString("asset_code"), rs.getString("shift_name"), rs.getInt("minutes"), rs.getBoolean("is_lead")))
                    .list();
            return new PeoplePlanView(from, to, rows, tasks, crew, canCreate);
        });
    }

    private Map<String, String> labels(String jsonText) {
        Map<String, String> result = new LinkedHashMap<>();
        if (jsonText == null) {
            return result;
        }
        result.putAll(json.readValue(jsonText, new tools.jackson.core.type.TypeReference<Map<String, String>>() {
        }));
        return result;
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
                        from shift_report_volume i
                                 join shift_report r on r.id = i.report_id
                                 join work_shift s on s.id = r.shift_id
                                 join service sv on sv.id = i.service_id
                        where s.project_id = ? and s.shift_date between ? and ? and i.kind = 'interval'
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
                          and not exists (select 1 from task t where t.service_id = sv.id and t.asset_id is not null
                                                                   and t.status_category <> 'cancelled')
                        order by sv.planned_start nulls last, sv.code
                        """)
                .param(projectId)
                .query((rs, n) -> new UnplannedService(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getString("name"), rs.getString("status"), rs.getObject("planned_start", LocalDate.class),
                        rs.getObject("planned_end", LocalDate.class)))
                .list();
    }

    // ---------------------------------------------------------------- зміни

    @Transactional
    public PlanSaveResult create(UUID projectId, PlanItemRequest request) {
        ProjectView project = editableProject(projectId);
        validate(project, request);
        UUID id = tasks.planService(project, request.serviceId(), request.assetId(), request.startDate(), request.endDate(),
                request.note());
        PlanItemView item = get(id);
        audit.record("equipment_plan", id, "create", Map.of("asset", item.assetCode(), "service", item.serviceCode(),
                "startDate", item.startDate(), "endDate", item.endDate(), "task", item.taskNumber()));
        return new PlanSaveResult(item, warnings(item));
    }

    @Transactional
    public PlanSaveResult update(UUID id, PlanItemRequest request) {
        PlanItemView existing = get(id);
        ProjectView project = editableProject(projectOf(id));
        if (request.version() == null || request.version() != existing.version()) {
            throw ApiException.conflict("stale_version");
        }
        if (!existing.serviceId().equals(request.serviceId())) {
            throw ApiException.validation("serviceId", "immutable");
        }
        validate(project, request);
        tasks.movePlan(id, request.assetId(), request.startDate(), request.endDate(), request.note(), request.version());
        PlanItemView item = get(id);
        Map<String, Object> changes = new LinkedHashMap<>();
        compare(changes, "asset", existing.assetCode(), item.assetCode());
        compare(changes, "startDate", existing.startDate(), item.startDate());
        compare(changes, "endDate", existing.endDate(), item.endDate());
        compare(changes, "note", existing.note(), item.note());
        if (!changes.isEmpty()) {
            audit.record("equipment_plan", id, "update", changes);
        }
        return new PlanSaveResult(item, warnings(item));
    }

    /** Смуга зникає з календаря: задача лишається, без обладнання. */
    @Transactional
    public void delete(UUID id) {
        PlanItemView existing = get(id);
        editableProject(projectOf(id));
        tasks.removeFromPlan(id);
        audit.record("equipment_plan", id, "delete", Map.of("asset", existing.assetCode(),
                "service", existing.serviceCode(), "startDate", existing.startDate(), "endDate", existing.endDate()));
    }

    // ---------------------------------------------------------------- допоміжне

    /** Смуга видимого проєкту (інакше 404); читається від імені системи — обладнання може бути не видне. */
    private PlanItemView get(UUID id) {
        requireView();
        projects.find(projectOf(id)).orElseThrow(ApiException::notFound);
        return asSystem(() -> db.sql(SELECT + " and t.id = ?").param(id).query(this::map).optional())
                .orElseThrow(ApiException::notFound);
    }

    private UUID projectOf(UUID taskId) {
        return asSystem(() -> db.sql("select project_id from task where id = ?").param(taskId)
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
            } else if (status.isPresent() && !tasks.unitPerformsService(request.assetId(), request.serviceId())) {
                errors.put("assetId", "service_not_supported");
            }
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
    }

    private List<PlanWarning> warnings(PlanItemView item) {
        return asSystem(() -> db.sql("""
                        select t.id, sv.code, t.planned_start, coalesce(t.planned_end, t.planned_start) as end_date
                        from task t
                                 join service sv on sv.id = t.service_id
                        where t.asset_id = ? and t.id <> ? and t.status_category <> 'cancelled'
                          and t.planned_start <= ? and coalesce(t.planned_end, t.planned_start) >= ?
                        order by t.planned_start
                        """)
                .params(item.assetId(), item.id(), item.endDate(), item.startDate())
                .query((rs, n) -> new PlanWarning("overlap", rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getObject("planned_start", LocalDate.class), rs.getObject("end_date", LocalDate.class)))
                .list());
    }

    private PlanItemView map(ResultSet rs, int rowNum) throws SQLException {
        return new PlanItemView(
                rs.getObject("id", UUID.class),
                rs.getLong("number"),
                rs.getString("title"),
                rs.getString("status_category"),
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
