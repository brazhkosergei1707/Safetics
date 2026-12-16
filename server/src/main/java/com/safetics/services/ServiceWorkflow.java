package com.safetics.services;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.safetics.assets.AttributeValidator;
import com.safetics.core.audit.AuditService;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;
import com.safetics.customers.CustomerDtos.CustomerView;
import com.safetics.customers.CustomerService;
import com.safetics.projects.ProjectDtos.ProjectView;
import com.safetics.projects.ProjectRoles;
import com.safetics.projects.ProjectService;
import com.safetics.reports.Units;
import com.safetics.reports.VolumeService;
import com.safetics.services.ServiceDtos.ServiceCreateRequest;
import com.safetics.services.ServiceDtos.ServiceProgress;
import com.safetics.services.ServiceDtos.ServiceTypeView;
import com.safetics.services.ServiceDtos.ServiceUpdateRequest;
import com.safetics.services.ServiceDtos.ServiceView;
import com.safetics.tasks.TaskDtos.TaskView;
import com.safetics.tasks.TaskWorkflow;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Послуги проєкту і їхній статус: заплановано → в роботі → завершено; скасовано.
 *
 * <p>Хто що може (видимість проєкту — RLS):
 * <ul>
 *   <li>менеджер (project.manage) — усе, зокрема повернути завершену чи скасовану;</li>
 *   <li>супервайзер проєкту (посада з роллю supervisor) — створювати, змінювати, брати в роботу,
 *       завершувати, скасовувати;</li>
 *   <li>планувальник (service.plan без project.manage — представник і менеджер замовника) —
 *       додавати, змінювати й скасовувати лише заплановані.</li>
 * </ul>
 *
 * <p>У кожної послуги є головна задача (тип — з типу послуги): створюється разом із послугою з тими
 * самими датами й відповідальним (за замовчуванням — супервайзер проєкту). Статус послуги веде
 * головна задача: «почати» / «завершити» / «скасувати» / «повернути» послугу — це перехід головної
 * задачі, а синхронізація задачі оновлює послугу. Без головної задачі послуги не буває.
 */
@Service
public class ServiceWorkflow {

    private static final TypeReference<Map<String, Object>> ATTRIBUTES = new TypeReference<>() {
    };

    private static final String SELECT = """
            select s.id, s.project_id, p.code as project_code, s.service_type_id, t.code as type_code, s.code, s.name,
                   coalesce(s.customer_id, p.customer_id) as customer_id, c.name as customer_name,
                   s.status, s.attributes, s.planned_start, s.planned_end, s.actual_start, s.actual_end,
                   s.cancel_reason, mt.id as main_task_id, mt.number as main_task_number, mt.task_type_id as main_task_type_id,
                   mt.assignee_id, au.full_name as assignee_name,
                   exists (select 1 from task pt where pt.service_id = s.id and pt.asset_id is not null
                                                  and pt.status_category <> 'cancelled') as dates_from_plan,
                   t.unit, s.contract_quantity, t.contract_quantity as type_contract_quantity,
                   mt.asset_id as main_asset_id, ma.code as main_asset_code,
                   mt.planned_start as main_start, mt.planned_end as main_end,
                   s.version, s.created_at
            from service s
                     join service_type t on t.id = s.service_type_id
                     join project p on p.id = s.project_id
                     left join customer c on c.id = coalesce(s.customer_id, p.customer_id)
                     left join task mt on mt.id = s.main_task_id
                     left join app_user au on au.id = mt.assignee_id
                     left join asset ma on ma.id = mt.asset_id
            """;

    /** Що може поточний користувач на цьому проєкті. */
    private record Actor(boolean manage, boolean supervisor, boolean plan) {
        boolean worksOnSite() {
            return manage || supervisor;
        }

        boolean any() {
            return manage || supervisor || plan;
        }
    }

    private final JdbcClient db;
    private final JsonMapper json;
    private final ProjectService projects;
    private final ProjectRoles roles;
    private final ServiceTypeService types;
    private final CustomerService customers;
    private final TaskWorkflow tasks;
    private final AuditService audit;
    private final VolumeService volumes;

    public ServiceWorkflow(JdbcClient db, JsonMapper json, ProjectService projects, ProjectRoles roles,
                           ServiceTypeService types, CustomerService customers, TaskWorkflow tasks, AuditService audit,
                           VolumeService volumes) {
        this.volumes = volumes;
        this.db = db;
        this.json = json;
        this.projects = projects;
        this.roles = roles;
        this.types = types;
        this.customers = customers;
        this.tasks = tasks;
        this.audit = audit;
    }

    // ---------------------------------------------------------------- читання

    public List<ServiceView> list(UUID projectId, String status, UUID typeId) {
        projects.get(projectId);
        StringBuilder where = new StringBuilder(" where s.project_id = ?");
        List<Object> params = new ArrayList<>(List.of(projectId));
        if (status != null && !status.isBlank()) {
            where.append(" and s.status = ?");
            params.add(status);
        }
        if (typeId != null) {
            where.append(" and s.service_type_id = ?");
            params.add(typeId);
        }
        return db.sql(SELECT + where + """
                         order by case s.status when 'in_progress' then 0 when 'planned' then 1 when 'completed' then 2 else 3 end,
                                  s.planned_start nulls last, s.code
                        """)
                .params(params).query(this::map).list();
    }

    public ServiceView get(UUID id) {
        return find(id).orElseThrow(ApiException::notFound);
    }

    public Optional<ServiceView> find(UUID id) {
        return db.sql(SELECT + " where s.id = ?").param(id).query(this::map).optional();
    }

    /** Прогрес послуги з рапортів: виконано / залишок / % від обсягу за договором. */
    @Transactional(readOnly = true)
    public ServiceProgress progress(UUID id) {
        get(id);
        return volumes.progress(id);
    }

    // ---------------------------------------------------------------- зміни

    @Transactional
    public ServiceView create(UUID projectId, ServiceCreateRequest request) {
        ProjectView project = openProject(projectId);
        Actor actor = actor(project);
        if (!actor.any()) {
            throw forbidden();
        }
        ServiceTypeView type = types.find(request.typeId())
                .orElseThrow(() -> ApiException.validation("typeId", "not_found"));
        if (type.archived()) {
            throw ApiException.validation("typeId", "archived");
        }
        if (type.taskTypeId() == null) {
            throw ApiException.validation("typeId", "no_task_type");
        }
        UUID customerId = customer(project, request.customerId(), request.newCustomerName(), null);
        checkDates(request.plannedStart(), request.plannedEnd());
        Map<String, Object> attributes = validAttributes(type, request.attributes());
        checkContract(request.contractQuantity());
        // Робоча одиниця — лише для тих, хто веде роботу на проєкті (замовник не обирає)
        UUID unit = actor.worksOnSite() ? request.assetId() : null;
        if (unit != null) {
            tasks.checkUnit(project, unit, type.id(), request.plannedStart(), request.plannedEnd());
        }
        // Номер — заданий (API, імпорт) або наступний за префіксом типу; назва за замовчуванням — номер
        String code = request.code() == null || request.code().isBlank() ? nextCode(projectId, type) : request.code().trim();
        String name = request.name() == null || request.name().isBlank() ? code : request.name().trim();

        UUID id = db.sql("""
                        insert into service (company_id, project_id, service_type_id, code, name, customer_id, attributes,
                                             planned_start, planned_end, contract_quantity, created_by)
                        values (?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?, ?, ?)
                        returning id
                        """)
                .params(TenantContext.requireCompanyId(), projectId, type.id(), code,
                        name, customerId, json.writeValueAsString(attributes),
                        request.plannedStart(), request.plannedEnd(),
                        Units.toBase(type.unit(), request.contractQuantity()), currentUserId())
                .query(UUID.class).single();
        audit.record("service", id, "create", Map.of("projectId", projectId, "type", type.code(), "code", code));
        // Замовник відповідального не обирає — супервайзер проєкту
        UUID assignee = actor.worksOnSite() ? request.assigneeId() : null;
        UUID mainTask = tasks.createMainTask(project, type.taskTypeId(), id, code, assignee,
                request.plannedStart(), request.plannedEnd());
        db.sql("update service set main_task_id = ? where id = ?").params(mainTask, id).update();
        if (unit != null) {
            tasks.planService(project, id, unit, request.plannedStart(),
                    request.plannedEnd() != null ? request.plannedEnd() : request.plannedStart(), null);
        }
        return get(id);
    }

    @Transactional
    public ServiceView update(UUID id, ServiceUpdateRequest request) {
        ServiceView existing = get(id);
        ProjectView project = openProject(existing.projectId());
        Actor actor = actor(project);
        requireEditable(existing, actor);
        if (request.version() != existing.version()) {
            throw ApiException.conflict("stale_version");
        }
        ServiceTypeView type = types.get(existing.typeId());
        UUID customerId = customer(project, request.customerId(), request.newCustomerName(),
                ownCustomer(existing, project));
        checkDates(request.plannedStart(), request.plannedEnd());
        // Робоча одиниця головної задачі: з нею дати запиту — дати її смуги в календарі
        UUID unit = actor.worksOnSite() ? request.assetId() : existing.assetId();
        LocalDate unitEnd = request.plannedEnd() != null ? request.plannedEnd() : request.plannedStart();
        boolean unitChanged = !Objects.equals(unit, existing.assetId());
        if (unit != null && (unitChanged || !Objects.equals(request.plannedStart(), existing.assetStart())
                || !Objects.equals(unitEnd, existing.assetEnd()))) {
            tasks.checkUnit(project, unit, type.id(), request.plannedStart(), unitEnd);
        }
        // Замовник не переносить послугу в календарі одиниці
        if (!actor.worksOnSite() && unit != null && (!Objects.equals(request.plannedStart(), existing.assetStart())
                || !Objects.equals(unitEnd, existing.assetEnd()))) {
            throw ApiException.validation("plannedStart", "from_plan");
        }
        // Послуга в календарі (інші смуги): дати — із задач з обладнанням, у послузі не змінюються
        if (unit == null && existing.datesFromPlan() && existing.assetId() == null
                && (!Objects.equals(request.plannedStart(), existing.plannedStart())
                || !Objects.equals(request.plannedEnd(), existing.plannedEnd()))) {
            throw ApiException.validation("plannedStart", "from_plan");
        }
        Map<String, Object> attributes = validAttributes(type, request.attributes());
        checkContract(request.contractQuantity());
        // Значення полів, яких уже немає в схемі типу, не губляться
        existing.attributes().forEach((key, value) -> {
            if (type.fields().stream().noneMatch(f -> f.key().equals(key))) {
                attributes.putIfAbsent(key, value);
            }
        });

        int updated = db.sql("""
                        update service
                        set code = ?, name = ?, customer_id = ?, attributes = cast(? as jsonb), planned_start = ?,
                            planned_end = ?, contract_quantity = ?, version = version + 1, updated_at = now()
                        where id = ? and version = ?
                        """)
                .params(request.code().trim(), blankToNull(request.name()), customerId, json.writeValueAsString(attributes),
                        request.plannedStart(), request.plannedEnd(), Units.toBase(type.unit(), request.contractQuantity()),
                        id, request.version())
                .update();
        if (updated == 0) {
            throw ApiException.conflict("stale_version");
        }
        UUID mainTask = mainTaskId(id);
        if (mainTask != null) {
            // Замовник головної задачі йде за послугою (від імені системи: задачу може не бачити той, хто змінює)
            String previous = db.sql("select coalesce(current_setting('app.system', true), '')").query(String.class).single();
            db.sql("select set_config('app.system', 'on', true)").query(String.class).single();
            try {
                db.sql("update task set customer_id = ? where id = ? and customer_id is distinct from ?")
                        .params(customerId, mainTask, customerId).update();
            } finally {
                db.sql("select set_config('app.system', ?, true)").param(previous).query(String.class).single();
            }
        }
        if (mainTask != null && actor.worksOnSite()) {
            if (unit != null && existing.assetId() == null) {
                tasks.planService(project, id, unit, request.plannedStart(), unitEnd, null);
            } else if (unit != null && (unitChanged || !Objects.equals(request.plannedStart(), existing.assetStart())
                    || !Objects.equals(unitEnd, existing.assetEnd()))) {
                TaskView main = tasks.get(mainTask);
                tasks.movePlan(mainTask, unit, request.plannedStart(), unitEnd, main.description(), main.version());
            } else if (unit == null && existing.assetId() != null) {
                tasks.removeFromPlan(mainTask);
            }
        }
        if (mainTask != null) {
            tasks.syncMainTask(mainTask, request.plannedStart(), unit != null ? unitEnd : request.plannedEnd(),
                    actor.worksOnSite(), request.assigneeId());
        }
        ServiceView saved = get(id);
        Map<String, Object> changes = changes(existing, saved);
        if (!changes.isEmpty()) {
            audit.record("service", id, "update", changes);
        }
        return saved;
    }

    /** Послуга, створена правилом задачі: id, код, головна задача. */
    public record CreatedByRule(UUID id, String code, UUID mainTaskId) {
    }

    /** Результат правила: створена послуга або причина пропуску (type_not_found, no_customer). */
    public record RuleResult(CreatedByRule created, String skipped) {
    }

    /**
     * Правило create_service у задачі (від імені системи — права перевірено, коли змінювали задачу): з
     * послугою задачі — код послуги + суфікс (зайнятий — з номером: -B2, -B3…); без послуги — лічильник у
     * проєкті й типі послуги (КОД_ТИПУ-001). Замовник постійного проєкту — із задачі, інакше з послуги;
     * немає — пропуск no_customer. Поля — з послуги задачі, без неї — з полів задачі з тим самим ключем.
     */
    @Transactional
    public RuleResult createByRule(UUID projectId, ServiceView source, UUID taskCustomerId, Map<String, Object> taskAttributes,
                                   String typeCode, String suffix) {
        String previous = db.sql("select coalesce(current_setting('app.system', true), '')").query(String.class).single();
        db.sql("select set_config('app.system', 'on', true)").query(String.class).single();
        try {
            Optional<ServiceTypeView> found = types.findByCode(typeCode).filter(x -> !x.archived() && x.taskTypeId() != null);
            if (found.isEmpty()) {
                return new RuleResult(null, "type_not_found");
            }
            ServiceTypeView type = found.get();
            ProjectView project = projects.get(projectId);
            UUID customerId = null;
            if (project.customerId() == null) {
                customerId = taskCustomerId != null ? taskCustomerId : source != null ? source.customerId() : null;
                if (customerId == null) {
                    return new RuleResult(null, "no_customer");
                }
            }
            String code;
            if (source != null) {
                String base = source.code() + (suffix == null ? "" : suffix);
                code = base;
                for (int n = 2; exists(project.id(), code); n++) {
                    code = base + n;
                }
            } else {
                code = nextCode(project.id(), type);
            }
            Map<String, Object> from = source != null ? source.attributes() : taskAttributes;
            Map<String, Object> attributes = new LinkedHashMap<>();
            type.fields().forEach(f -> {
                Object value = from.get(f.key());
                if (value != null) {
                    attributes.put(f.key(), value);
                }
            });
            UUID id = db.sql("""
                            insert into service (company_id, project_id, service_type_id, code, name, customer_id, attributes,
                                                 created_by)
                            values (?, ?, ?, ?, ?, ?, cast(? as jsonb), ?)
                            returning id
                            """)
                    .params(TenantContext.requireCompanyId(), project.id(), type.id(), code, code, customerId,
                            json.writeValueAsString(attributes), currentUserId())
                    .query(UUID.class).single();
            audit.record("service", id, "create", Map.of("projectId", project.id(), "type", type.code(), "code", code,
                    "byRule", source != null ? source.code() : "task"));
            UUID mainTask = tasks.createMainTask(project, type.taskTypeId(), id, code, null, null, null);
            db.sql("update service set main_task_id = ? where id = ?").params(mainTask, id).update();
            return new RuleResult(new CreatedByRule(id, code, mainTask), null);
        } finally {
            db.sql("select set_config('app.system', ?, true)").param(previous).query(String.class).single();
        }
    }

    /** Наступний номер послуги: префікс типу + порядковий номер у проєкті й типі (BH-001); зайняті пропускаються. */
    private String nextCode(UUID projectId, ServiceTypeView type) {
        String prefix = type.numberPrefix() + "-";
        long n = db.sql("select count(*) from service where project_id = ? and service_type_id = ?")
                .params(projectId, type.id()).query(Long.class).single() + 1;
        String code = prefix + String.format("%03d", n);
        while (exists(projectId, code)) {
            n++;
            code = prefix + String.format("%03d", n);
        }
        return code;
    }

    private boolean exists(UUID projectId, String code) {
        return Boolean.TRUE.equals(db.sql("select exists (select 1 from service where project_id = ? and code = ?)")
                .params(projectId, code).query(Boolean.class).single());
    }

    /** Заплановано → в роботі: головна задача — в роботу. Фактичний початок — зараз. */
    @Transactional
    public ServiceView start(UUID id) {
        ServiceView existing = get(id);
        ProjectView project = openProject(existing.projectId());
        if (!actor(project).worksOnSite()) {
            throw forbidden();
        }
        requireStatus(existing, "planned");
        return viaMainTask(existing, "active", null, "in_progress", "actual_start = now()", null);
    }

    /**
     * В роботі → завершено: головна задача — виконано (closingValues — її форма закриття; поля з
     * ключами полів послуги записуються в послугу). Фактичний кінець — зараз.
     */
    @Transactional
    public ServiceView complete(UUID id, Map<String, Object> closingValues) {
        ServiceView existing = get(id);
        ProjectView project = openProject(existing.projectId());
        if (!actor(project).worksOnSite()) {
            throw forbidden();
        }
        requireStatus(existing, "in_progress");
        return viaMainTask(existing, "done", closingValues, "completed", "actual_end = now()", null);
    }

    /** Заплановано / в роботі → скасовано (з причиною), і головна задача теж. Планувальник — лише заплановані. */
    @Transactional
    public ServiceView cancel(UUID id, String reason) {
        ServiceView existing = get(id);
        ProjectView project = openProject(existing.projectId());
        Actor actor = actor(project);
        requireEditable(existing, actor);
        transition(existing, existing.status(), "cancelled", "cancel_reason = ?", reason.trim());
        UUID mainTask = mainTaskId(id);
        if (mainTask != null) {
            tasks.moveMainTask(mainTask, "cancelled", null);
        }
        return get(id);
    }

    /** Лише менеджер: завершена → в роботі, скасована → заплановано; головна задача повертається теж. */
    @Transactional
    public ServiceView reopen(UUID id) {
        ServiceView existing = get(id);
        ProjectView project = openProject(existing.projectId());
        if (!actor(project).manage()) {
            throw forbidden();
        }
        return switch (existing.status()) {
            case "completed" -> viaMainTask(existing, "active", null, "in_progress", "actual_end = null", null);
            case "cancelled" -> viaMainTask(existing, "new", null, "planned", "cancel_reason = null", null);
            default -> throw ApiException.conflict("invalid_transition");
        };
    }

    /**
     * Перехід головної задачі в категорію; синхронізація задачі оновлює послугу. Якщо послуга після
     * цього ще не в потрібному статусі (задача вже була в категорії, тип без синхронізації) — напряму.
     */
    private ServiceView viaMainTask(ServiceView existing, String taskCategory, Map<String, Object> closingValues,
                                    String to, String extraSet, String extraParam) {
        UUID mainTask = mainTaskId(existing.id());
        if (mainTask != null) {
            tasks.moveMainTask(mainTask, taskCategory, closingValues);
        }
        String status = db.sql("select status from service where id = ?").param(existing.id()).query(String.class).single();
        if (!to.equals(status)) {
            return transition(existing, existing.status(), to, extraSet, extraParam);
        }
        return get(existing.id());
    }

    private UUID mainTaskId(UUID serviceId) {
        return db.sql("select main_task_id from service where id = ?").param(serviceId).query(UUID.class).optional()
                .orElse(null);
    }

    private static void requireStatus(ServiceView service, String status) {
        if (!status.equals(service.status())) {
            throw ApiException.conflict("invalid_transition");
        }
    }

    // ---------------------------------------------------------------- правила

    private ServiceView transition(ServiceView existing, String from, String to, String extraSet, String extraParam) {
        if (!from.equals(existing.status())) {
            throw ApiException.conflict("invalid_transition");
        }
        List<Object> params = new ArrayList<>();
        params.add(to);
        if (extraParam != null) {
            params.add(extraParam);
        }
        params.add(existing.id());
        params.add(from);
        int updated = db.sql("update service set status = ?, " + extraSet
                        + ", version = version + 1, updated_at = now() where id = ? and status = ?")
                .params(params).update();
        if (updated == 0) {
            throw ApiException.conflict("invalid_transition");
        }
        audit.record("service", existing.id(), "status",
                extraParam == null ? Map.of("from", from, "to", to) : Map.of("from", from, "to", to, "reason", extraParam));
        return get(existing.id());
    }

    /** Змінювати можна заплановані й у роботі; планувальнику (замовнику) — лише заплановані. */
    private static void requireEditable(ServiceView service, Actor actor) {
        if (!actor.any()) {
            throw forbidden();
        }
        boolean open = "planned".equals(service.status()) || "in_progress".equals(service.status());
        if (!open) {
            throw ApiException.conflict("service_closed");
        }
        if (!actor.worksOnSite() && !"planned".equals(service.status())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "only_planned", Map.of());
        }
    }

    /** Може створювати послуги на проєкті (імпорт); worksOnSite — обирає відповідального й робочу одиницю. */
    public boolean[] importRights(ProjectView project) {
        Actor actor = actor(project);
        return new boolean[] {actor.any(), actor.worksOnSite()};
    }

    private Actor actor(ProjectView project) {
        Set<String> authorities = new LinkedHashSet<>();
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null) {
            for (GrantedAuthority authority : authentication.getAuthorities()) {
                authorities.add(authority.getAuthority());
            }
        }
        return new Actor(authorities.contains("project.manage"), roles.isSupervisor(project),
                authorities.contains("service.plan"));
    }

    private ProjectView openProject(UUID projectId) {
        ProjectView project = projects.get(projectId);
        if ("closed".equals(project.status())) {
            throw ApiException.conflict("project_closed");
        }
        return project;
    }

    /**
     * Замовник послуги. Проєкт із замовником — завжди він (у послузі не зберігається). Проєкт без
     * замовника — обов'язковий: наявний (з client.create — будь-який замовник компанії, інакше —
     * видимий) або новий за назвою (client.create).
     */
    private UUID customer(ProjectView project, UUID requested, String newName, UUID current) {
        return resolveCustomer(project, requested, newName, current, "service");
    }

    /**
     * Замовник послуги або задачі: у проєкті із замовником — порожньо (інший — project_has_customer); без
     * замовника — обов'язковий наявний або новий за назвою (потрібен client.create). source — для аудиту.
     */
    public UUID resolveCustomer(ProjectView project, UUID requested, String newName, UUID current, String source) {
        boolean creates = newName != null && !newName.isBlank();
        if (project.customerId() != null) {
            if (creates || (requested != null && !requested.equals(project.customerId()))) {
                throw ApiException.validation("customerId", "project_has_customer");
            }
            return null;
        }
        boolean canCreate = authorities().contains("client.create");
        if (creates) {
            if (!canCreate) {
                throw new ApiException(HttpStatus.FORBIDDEN, "forbidden", Map.of());
            }
            return customers.createByName(newName, source);
        }
        if (requested == null) {
            throw ApiException.validation("customerId", "required");
        }
        if (!requested.equals(current)) {
            CustomerView customer = (canCreate ? customers.findInCompany(requested) : customers.find(requested))
                    .orElseThrow(() -> ApiException.validation("customerId", "not_found"));
            if (customer.archived()) {
                throw ApiException.validation("customerId", "archived");
            }
        }
        return requested;
    }

    /**
     * Замовники для вибору в послузі проєкту без замовника: з client.create — усі замовники компанії
     * (лише назви), інакше — видимі за правами.
     */
    public List<ServiceDtos.CustomerOption> customerOptions(UUID projectId, String query) {
        projects.get(projectId);
        List<CustomerView> list = authorities().contains("client.create") ? customers.listInCompany(query)
                : authorities().contains("client.view") ? customers.list(query, false) : List.of();
        return list.stream().map(c -> new ServiceDtos.CustomerOption(c.id(), c.name())).toList();
    }

    /** Послуги замовника на видимих проєктах (зокрема послуги проєктів без замовника). */
    public List<ServiceView> forCustomer(UUID customerId) {
        customers.get(customerId);
        return db.sql(SELECT + """
                         where coalesce(s.customer_id, p.customer_id) = ?
                         order by case s.status when 'in_progress' then 0 when 'planned' then 1 when 'completed' then 2 else 3 end,
                                  s.planned_start desc nulls last, s.code
                        """)
                .param(customerId).query(this::map).list();
    }

    private static Set<String> authorities() {
        Set<String> result = new LinkedHashSet<>();
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null) {
            for (GrantedAuthority authority : authentication.getAuthorities()) {
                result.add(authority.getAuthority());
            }
        }
        return result;
    }

    private static UUID ownCustomer(ServiceView service, ProjectView project) {
        return project.customerId() == null ? service.customerId() : null;
    }

    private static void checkContract(BigDecimal contract) {
        if (contract != null && contract.signum() <= 0) {
            throw ApiException.validation("contractQuantity", "too_small");
        }
    }

    private static void checkDates(LocalDate start, LocalDate end) {
        if (start != null && end != null && end.isBefore(start)) {
            throw ApiException.validation("plannedEnd", "before_start");
        }
    }

    private static Map<String, Object> validAttributes(ServiceTypeView type, Map<String, Object> input) {
        AttributeValidator.Result result = AttributeValidator.validate(type.fields(), input);
        if (!result.isValid()) {
            Map<String, String> errors = new LinkedHashMap<>();
            result.errors().forEach((key, code) -> errors.put("attributes." + key, code));
            throw ApiException.validation(errors);
        }
        return new LinkedHashMap<>(result.values());
    }

    private static Map<String, Object> changes(ServiceView before, ServiceView after) {
        Map<String, Object> changes = new LinkedHashMap<>();
        compare(changes, "code", before.code(), after.code());
        compare(changes, "name", before.name(), after.name());
        compare(changes, "customerId", before.customerId(), after.customerId());
        compare(changes, "plannedStart", before.plannedStart(), after.plannedStart());
        compare(changes, "plannedEnd", before.plannedEnd(), after.plannedEnd());
        compare(changes, "contractQuantity", before.contractQuantity(), after.contractQuantity());
        Set<String> keys = new LinkedHashSet<>(before.attributes().keySet());
        keys.addAll(after.attributes().keySet());
        for (String key : keys) {
            compare(changes, "attributes." + key, before.attributes().get(key), after.attributes().get(key));
        }
        return changes;
    }

    private static void compare(Map<String, Object> changes, String key, Object before, Object after) {
        boolean same = before instanceof Number && after instanceof Number
                ? new BigDecimal(before.toString()).compareTo(new BigDecimal(after.toString())) == 0
                : Objects.equals(before, after);
        if (!same) {
            changes.put(key, Arrays.asList(before == null ? null : before.toString(), after == null ? null : after.toString()));
        }
    }

    private static ApiException forbidden() {
        return new ApiException(HttpStatus.FORBIDDEN, "forbidden", Map.of());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static UUID currentUserId() {
        return TenantContext.current().map(TenantContext.Tenant::userId).orElse(null);
    }

    private ServiceView map(ResultSet rs, int rowNum) throws SQLException {
        return new ServiceView(
                rs.getObject("id", UUID.class),
                rs.getObject("project_id", UUID.class),
                rs.getString("project_code"),
                rs.getObject("service_type_id", UUID.class),
                rs.getString("type_code"),
                rs.getString("code"),
                rs.getString("name"),
                rs.getObject("customer_id", UUID.class),
                rs.getString("customer_name"),
                rs.getString("status"),
                json.readValue(rs.getString("attributes"), ATTRIBUTES),
                rs.getObject("planned_start", LocalDate.class),
                rs.getObject("planned_end", LocalDate.class),
                rs.getObject("actual_start", OffsetDateTime.class),
                rs.getObject("actual_end", OffsetDateTime.class),
                rs.getString("cancel_reason"),
                rs.getObject("main_task_id", UUID.class),
                rs.getObject("main_task_number") == null ? null : rs.getLong("main_task_number"),
                rs.getObject("main_task_type_id", UUID.class),
                rs.getObject("assignee_id", UUID.class),
                rs.getString("assignee_name"),
                rs.getBoolean("dates_from_plan"),
                rs.getString("unit"),
                rs.getBigDecimal("contract_quantity") == null ? null
                        : Units.plain(Units.fromBase(rs.getString("unit"), rs.getBigDecimal("contract_quantity"))),
                rs.getBigDecimal("type_contract_quantity") == null ? null
                        : Units.plain(Units.fromBase(rs.getString("unit"), rs.getBigDecimal("type_contract_quantity"))),
                rs.getObject("main_asset_id", UUID.class),
                rs.getString("main_asset_code"),
                rs.getObject("main_asset_id") == null ? null : rs.getObject("main_start", LocalDate.class),
                rs.getObject("main_asset_id") == null ? null : rs.getObject("main_end", LocalDate.class),
                rs.getInt("version"),
                rs.getObject("created_at", OffsetDateTime.class));
    }
}
