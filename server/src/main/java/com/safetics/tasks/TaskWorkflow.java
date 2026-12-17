package com.safetics.tasks;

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
import com.safetics.assets.FieldDefinition;
import com.safetics.core.audit.AuditService;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;
import com.safetics.projects.ProjectDtos.ProjectView;
import com.safetics.projects.ProjectRoles;
import com.safetics.projects.ProjectService;
import com.safetics.tasks.TaskDtos.TaskConsumableRequest;
import com.safetics.tasks.TaskDtos.TaskConsumableView;
import com.safetics.tasks.TaskDtos.TaskConsumablesRequest;
import com.safetics.tasks.TaskDtos.TaskConsumablesView;
import com.safetics.tasks.TaskDtos.TaskCreateRequest;
import com.safetics.tasks.TaskDtos.TaskHistoryEntry;
import com.safetics.tasks.TaskDtos.TaskLinksView;
import com.safetics.tasks.TaskDtos.TaskRef;
import com.safetics.tasks.TaskDtos.TaskRule;
import com.safetics.tasks.TaskDtos.TaskStatusDefinition;
import com.safetics.tasks.TaskDtos.TaskStatusRequest;
import com.safetics.tasks.TaskDtos.TaskTypeRequest;
import com.safetics.tasks.TaskDtos.TaskTypeView;
import com.safetics.tasks.TaskDtos.TaskUpdateRequest;
import com.safetics.tasks.TaskDtos.TaskView;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Задачі: створення, зміни, статуси за категоріями, зв'язки, історія.
 *
 * <p>Правила переходів (за категорією статусу):
 * <ul>
 *   <li>в active — немає незавершених задач, що блокують цю; записується фактичний початок;</li>
 *   <li>в done — те саме + заповнена форма закриття + (якщо тип вимагає) закриті підзадачі;
 *       записується фактичний кінець;</li>
 *   <li>з done / cancelled назад — лише менеджер або супервайзер проєкту.</li>
 * </ul>
 * Якщо тип синхронізує послугу: задача в роботі → послуга «в роботі», завершена → «завершено», а
 * значення форми закриття з ключами полів послуги (actualDepth) записуються в послугу. Головна задача
 * послуги (service.main_task_id) ще й скасовує / повертає послугу та переносить у неї планові дати.
 *
 * <p>Права: менеджер (project.manage) і супервайзер проєкту — усе; виконавець — статус, дати
 * (план / прогноз) і форма закриття своїх задач; решта з task.view — перегляд.
 *
 * <p>Підтвердження (requires_approval): закриття виконавцем переводить задачу в перший статус категорії
 * review («На перевірці») і на погоджувача (approver_id), хто виконав — у performer_id. З перевірки
 * переводить лише погоджувач (або менеджер): у done — «Перевірено», назад у new / active — повернуто з
 * коментарем, задача знову на виконавці. Погоджувач за замовчуванням — з попередньої задачі того ж типу
 * (та сама бурова), інакше супервайзер проєкту.
 */
@Service
public class TaskWorkflow {

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };
    private static final Set<String> CLOSED = Set.of("done", "cancelled");
    /** Категорії, де задача ще потребує дії (і для «блокує»). */
    private static final Set<String> WORKING = Set.of("active", "review", "done");

    private static final String SELECT = """
            select t.id, t.number, t.project_id, p.code as project_code, t.task_type_id, tt.code as type_code, t.title,
                   t.description, t.status, t.status_category, t.assignee_id, au.full_name as assignee_name,
                   t.requires_approval, t.approver_id, vu.full_name as approver_name, t.performer_id,
                   eu.full_name as performer_name,
                   t.author_id, ou.full_name as author_name, t.service_id, s.code as service_code, t.asset_id, a.code as asset_code,
                   t.parent_id, pt.number as parent_number, t.work_shift_id, t.planned_start, t.planned_end, t.forecast_end,
                   t.actual_start, t.actual_end, t.attributes, t.closing_values, t.version, t.created_at,
                   case when tt.has_customer then coalesce(t.customer_id, p.customer_id) end as customer_id, cu.name as customer_name,
                   (select count(*) from task_link l join task b on b.id = l.from_task
                    where l.to_task = t.id and l.kind = 'blocks' and b.status_category not in ('done', 'cancelled')) as open_blockers,
                   (select count(*) from task c where c.parent_id = t.id) as children_total,
                   (select count(*) from task c where c.parent_id = t.id
                    and c.status_category not in ('done', 'cancelled')) as children_open
            from task t
                     join project p on p.id = t.project_id
                     join task_type tt on tt.id = t.task_type_id
                     left join app_user au on au.id = t.assignee_id
                     left join app_user vu on vu.id = t.approver_id
                     left join app_user eu on eu.id = t.performer_id
                     left join app_user ou on ou.id = t.author_id
                     left join service s on s.id = t.service_id
                     left join asset a on a.id = t.asset_id
                     left join task pt on pt.id = t.parent_id
                     left join customer cu on cu.id = case when tt.has_customer then coalesce(t.customer_id, p.customer_id) end
            """;

    private record Actor(boolean manage, boolean supervisor, UUID userId) {
        boolean full() {
            return manage || supervisor;
        }
    }

    public record Filter(String category, UUID assigneeId, UUID typeId, UUID serviceId) {
    }

    private final JdbcClient db;
    private final JsonMapper json;
    private final ProjectService projects;
    private final ProjectRoles roles;
    private final TaskTypeService types;
    private final AuditService audit;
    /** Послуги з правил (create_service): лінива залежність — ServiceWorkflow сам залежить від задач. */
    private final org.springframework.beans.factory.ObjectProvider<com.safetics.services.ServiceWorkflow> services;

    private final com.safetics.warehouse.StockService stock;

    public TaskWorkflow(JdbcClient db, JsonMapper json, ProjectService projects, ProjectRoles roles,
                        TaskTypeService types, AuditService audit,
                        org.springframework.beans.factory.ObjectProvider<com.safetics.services.ServiceWorkflow> services,
                        com.safetics.warehouse.StockService stock) {
        this.services = services;
        this.stock = stock;
        this.db = db;
        this.json = json;
        this.projects = projects;
        this.roles = roles;
        this.types = types;
        this.audit = audit;
    }

    // ---------------------------------------------------------------- читання

    public List<TaskView> list(UUID projectId, Filter filter) {
        projects.get(projectId);
        StringBuilder where = new StringBuilder(" where t.project_id = ?");
        List<Object> params = new ArrayList<>(List.of(projectId));
        appendFilter(filter, where, params);
        return db.sql(SELECT + where + " order by t.number").params(params).query(this::map).list();
    }

    /** Задачі поточного користувача з усіх видимих проєктів; за замовчуванням — відкриті. */
    public List<TaskView> mine(boolean includeClosed) {
        String where = " where t.assignee_id = app_user_id()"
                + (includeClosed ? "" : " and t.status_category in ('new', 'active', 'review')");
        return db.sql(SELECT + where + " order by t.planned_end nulls last, t.number").query(this::map).list();
    }

    public TaskView get(UUID id) {
        return find(id).orElseThrow(ApiException::notFound);
    }

    /**
     * Задачі послуги: головна, інші задачі з цією послугою і змінні рапорти, у журналі яких є час на
     * задачі цієї послуги (зв'язки рапорту). Лише ті, що користувач бачить.
     */
    public List<TaskView> forService(UUID serviceId) {
        UUID mainTask = db.sql("select main_task_id from service where id = ?").param(serviceId)
                .query((rs, n) -> Optional.ofNullable(rs.getObject("main_task_id", UUID.class))).optional()
                .orElseThrow(ApiException::notFound).orElse(null);
        return db.sql(SELECT + """
                         where t.service_id = :service
                            or exists (select 1 from task_link l join task st on st.id = l.to_task
                                       where l.from_task = t.id and l.kind = 'relates' and l.origin = 'report'
                                         and st.service_id = :service)
                         order by (t.id = cast(:main as uuid)) desc, (t.service_id is null), t.number
                        """)
                .param("service", serviceId).param("main", mainTask)
                .query(this::map).list();
    }

    /**
     * Задачі замовника на видимих проєктах: тип із «Замовник у задачі», замовник — задачі або проєкту.
     * Відкриті першими, далі за номером (новіші вище).
     */
    public List<TaskView> forCustomer(UUID customerId) {
        boolean visible = Boolean.TRUE.equals(db.sql("select exists (select 1 from customer where id = ?)").param(customerId)
                .query(Boolean.class).single());
        if (!visible) {
            throw ApiException.notFound();
        }
        return db.sql(SELECT + """
                         where tt.has_customer and coalesce(t.customer_id, p.customer_id) = ?
                         order by (t.status_category in ('done', 'cancelled')), t.number desc
                        """)
                .param(customerId).query(this::map).list();
    }

    /** Можливі погоджувачі проєкту: учасники компанії, які бачать проєкт, і представники його замовника з входом. */
    @Transactional(readOnly = true)
    public List<TaskDtos.ApproverOption> approverOptions(UUID projectId) {
        projects.get(projectId);
        return asSystem(() -> db.sql("""
                        select u.id, u.full_name, false as client
                        from membership m
                                 join role r on r.id = m.role_id
                                 join app_user u on u.id = m.user_id
                        where m.company_id = app_company_id() and m.status = 'active'
                          and r.base_code not in ('client_rep', 'client_manager')
                          and (exists (select 1 from role_permission rp
                                       where rp.role_id = m.role_id and rp.permission_code = 'project.access_all')
                               or exists (select 1 from project_access pa where pa.project_id = :project and pa.user_id = m.user_id))
                        union
                        select u.id, u.full_name, true as client
                        from customer_contact cc
                                 join project p on p.customer_id = cc.customer_id
                                 join membership m on m.company_id = cc.company_id and m.user_id = cc.user_id
                                 join role r on r.id = m.role_id
                                 join app_user u on u.id = cc.user_id
                        where p.id = :project and cc.archived_at is null and m.status = 'active' and r.base_code = 'client_rep'
                        order by client, full_name
                        """)
                .param("project", projectId)
                .query((rs, n) -> new TaskDtos.ApproverOption(rs.getObject("id", UUID.class), rs.getString("full_name"),
                        rs.getBoolean("client")))
                .list());
    }

    public Optional<TaskView> find(UUID id) {
        return db.sql(SELECT + " where t.id = ?").param(id).query(this::map).optional();
    }

    private static final TypeReference<Map<String, String>> NAMES = new TypeReference<>() {
    };

    /** Витрати задачі. Задачі зміни (рапорт, чек-лист) витрат не мають — вони в рапорті. */
    public TaskConsumablesView consumables(UUID id) {
        TaskView task = get(id);
        ProjectView project = projects.get(task.projectId());
        Actor actor = actor(project);
        boolean assignee = actor.userId() != null && actor.userId().equals(task.assigneeId());
        boolean canEdit = (actor.full() || assignee) && !CLOSED.contains(task.statusCategory())
                && !"closed".equals(project.status()) && task.workShiftId() == null;
        List<TaskConsumableView> items = db.sql("""
                        select c.item_id, i.code, i.name, i.unit, c.quantity, c.comment
                        from task_consumable c join consumable_item i on i.id = c.item_id
                        where c.task_id = ? order by c.sort_order
                        """)
                .param(id)
                .query((rs, n) -> new TaskConsumableView(rs.getObject("item_id", UUID.class), rs.getString("code"),
                        json.readValue(rs.getString("name"), NAMES), rs.getString("unit"), rs.getBigDecimal("quantity"),
                        rs.getString("comment")))
                .list();
        return new TaskConsumablesView(items, canEdit);
    }

    @Transactional
    public TaskConsumablesView setConsumables(UUID id, TaskConsumablesRequest request) {
        TaskView task = get(id);
        ProjectView project = openProject(task.projectId());
        Actor actor = actor(project);
        boolean assignee = actor.userId() != null && actor.userId().equals(task.assigneeId());
        if (!actor.full() && !assignee) {
            throw forbidden();
        }
        if (CLOSED.contains(task.statusCategory())) {
            throw ApiException.conflict("task_closed");
        }
        if (task.workShiftId() != null) {
            throw ApiException.conflict("shift_task_consumables");
        }
        Map<String, String> errors = new LinkedHashMap<>();
        for (int i = 0; i < request.items().size(); i++) {
            TaskConsumableRequest item = request.items().get(i);
            String prefix = "items[" + i + "].";
            Boolean general = db.sql("""
                            select not exists (select 1 from consumable_item_code c where c.item_id = i.id)
                            from consumable_item i where i.id = ? and i.archived_at is null and not i.serial_tracked
                            """)
                    .param(item.itemId()).query(Boolean.class).optional().orElse(null);
            if (general == null) {
                errors.put(prefix + "itemId", "not_found");
            } else if (!general) {
                errors.put(prefix + "itemId", "code_item");
            }
            if (item.quantity().signum() <= 0) {
                errors.put(prefix + "quantity", "too_small");
            }
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        List<Map<String, Object>> before = consumables(id).items().stream()
                .<Map<String, Object>>map(c -> Map.of("item", c.itemCode(), "quantity", c.quantity())).toList();
        db.sql("delete from task_consumable where task_id = ?").param(id).update();
        UUID companyId = TenantContext.requireCompanyId();
        for (int i = 0; i < request.items().size(); i++) {
            TaskConsumableRequest item = request.items().get(i);
            db.sql("""
                            insert into task_consumable (company_id, task_id, item_id, quantity, comment, sort_order, created_by)
                            values (?, ?, ?, ?, ?, ?, ?)
                            """)
                    .params(companyId, id, item.itemId(), item.quantity(), blankToNull(item.comment()), i, currentUserId())
                    .update();
        }
        List<Map<String, Object>> after = consumables(id).items().stream()
                .<Map<String, Object>>map(c -> Map.of("item", c.itemCode(), "quantity", c.quantity())).toList();
        if (!before.equals(after)) {
            history(id, "consumables", Map.of("before", before, "after", after));
            audit.record("task", id, "consumables", Map.of("items", after));
        }
        return consumables(id);
    }

    public TaskLinksView links(UUID id) {
        get(id);
        List<TaskRef> blocks = refs("""
                select l.id as link_id, t.id, t.number, t.title, t.status, t.status_category
                from task_link l join task t on t.id = l.to_task
                where l.from_task = ? and l.kind = 'blocks' order by t.number
                """, id);
        List<TaskRef> blockedBy = refs("""
                select l.id as link_id, t.id, t.number, t.title, t.status, t.status_category
                from task_link l join task t on t.id = l.from_task
                where l.to_task = ? and l.kind = 'blocks' order by t.number
                """, id);
        List<TaskRef> related = db.sql("""
                        select l.id as link_id, t.id, t.number, t.title, t.status, t.status_category
                        from task_link l join task t on t.id = case when l.from_task = :id then l.to_task else l.from_task end
                        where (l.from_task = :id or l.to_task = :id) and l.kind = 'relates' order by t.number
                        """)
                .param("id", id).query(TaskWorkflow::ref).list();
        List<TaskRef> children = refs("""
                select null::uuid as link_id, t.id, t.number, t.title, t.status, t.status_category
                from task t where t.parent_id = ? order by t.number
                """, id);
        return new TaskLinksView(blocks, blockedBy, related, children);
    }

    public List<TaskHistoryEntry> history(UUID id) {
        get(id);
        return db.sql("""
                        select h.id, u.full_name, h.action, h.changes, h.created_at
                        from task_history h left join app_user u on u.id = h.user_id
                        where h.task_id = ? order by h.created_at, h.id
                        """)
                .param(id)
                .query((rs, n) -> new TaskHistoryEntry(rs.getLong("id"), rs.getString("full_name"), rs.getString("action"),
                        rs.getString("changes") == null ? null : json.readValue(rs.getString("changes"), MAP),
                        rs.getObject("created_at", OffsetDateTime.class)))
                .list();
    }

    // ---------------------------------------------------------------- зміни

    @Transactional
    public TaskView create(UUID projectId, TaskCreateRequest request) {
        ProjectView project = openProject(projectId);
        Actor actor = actor(project);
        if (!actor.full()) {
            throw forbidden();
        }
        TaskTypeView type = types.find(request.typeId()).orElseThrow(() -> ApiException.validation("typeId", "not_found"));
        if (type.archived()) {
            throw ApiException.validation("typeId", "archived");
        }
        // Задача, що керує статусом послуги, — лише головна задача (створюється разом з послугою)
        if (type.syncService()) {
            throw ApiException.validation("typeId", "main_task_only");
        }
        checkSubject(type, project, request.serviceId(), request.assetId());
        if (request.parentId() != null) {
            TaskView parent = find(request.parentId()).orElseThrow(() -> ApiException.validation("parentId", "not_found"));
            if (!parent.projectId().equals(projectId)) {
                throw ApiException.validation("parentId", "other_project");
            }
            if (CLOSED.contains(parent.statusCategory())) {
                throw ApiException.validation("parentId", "closed");
            }
        }
        checkAssignee(project, request.assigneeId());
        checkDates(request.plannedStart(), request.plannedEnd());
        // Замовник у задачі (тип із «Замовник у задачі»): у проєкті із замовником — його, інакше обов'язковий
        UUID customerId = type.hasCustomer()
                ? services.getObject().resolveCustomer(project, request.customerId(), request.newCustomerName(), null, "task")
                : null;
        boolean serviceTask = "service".equals(type.subjectKind());
        UUID planAsset = serviceTask ? request.assetId() : null;
        if (planAsset != null) {
            checkPlanAsset(project, planAsset, request.serviceId(), request.plannedStart(), request.plannedEnd());
        } else if (!serviceTask && request.plannedStart() == null) {
            throw ApiException.validation("plannedStart", "required");
        }
        Map<String, Object> attributes = validAttributes(type.fields(), request.attributes(), "attributes");
        TaskStatusDefinition initial = type.statuses().getFirst();
        boolean requiresApproval = request.requiresApproval() != null ? request.requiresApproval() : type.requiresApproval();
        UUID approverId = null;
        if (requiresApproval) {
            requireReviewStatus(type);
            approverId = request.approverId() != null ? request.approverId() : roleHolder("supervisor", project);
            if (approverId == null) {
                throw ApiException.validation("approverId", "required");
            }
            checkApprover(project, approverId);
        }

        // Назва за замовчуванням — назва типу + номер задачі (номер відомий після вставки)
        boolean defaultTitle = request.title() == null || request.title().isBlank();
        String title = defaultTitle ? localizedName(type.name()) : request.title().trim();
        UUID id = insertTask(projectId, type, initial, title, blankToNull(request.description()),
                request.assigneeId(), actor.userId(), request.serviceId(), request.assetId(), request.parentId(),
                request.plannedStart(), request.plannedEnd(), attributes, null, new Approval(requiresApproval, approverId));
        if (customerId != null) {
            db.sql("update task set customer_id = ? where id = ?").params(customerId, id).update();
        }
        if (defaultTitle) {
            title = title + " " + db.sql("select number from task where id = ?").param(id).query(Long.class).single();
            db.sql("update task set title = ? where id = ?").params(title, id).update();
        }
        history(id, "create", Map.of("type", type.code(), "title", title, "status", initial.code()));
        audit.record("task", id, "create", Map.of("projectId", projectId));
        runRules(get(id), type, project, "created", null, 0);
        if (planAsset != null) {
            syncServicePlanDates(request.serviceId());
        }
        return get(id);
    }

    @Transactional
    public TaskView update(UUID id, TaskUpdateRequest request) {
        TaskView existing = get(id);
        ProjectView project = openProject(existing.projectId());
        Actor actor = actor(project);
        boolean assignee = actor.userId() != null && actor.userId().equals(existing.assigneeId());
        if (!actor.full() && !assignee) {
            throw forbidden();
        }
        if (CLOSED.contains(existing.statusCategory())) {
            throw ApiException.conflict("task_closed");
        }
        if (request.version() != existing.version()) {
            throw ApiException.conflict("stale_version");
        }
        TaskTypeView type = types.get(existing.typeId());
        Map<String, Object> attributes = request.attributes() == null
                ? new LinkedHashMap<>(existing.attributes())
                : validAttributes(type.fields(), request.attributes(), "attributes");
        boolean serviceTask = "service".equals(type.subjectKind());
        UUID serviceId = serviceTask ? request.serviceId() : null;
        // Задача послуги може мати обладнання — це її смуга в календарі
        UUID assetId = "asset".equals(type.subjectKind()) || serviceTask ? request.assetId() : null;
        LocalDate plannedStart = request.plannedStart();
        if (plannedStart == null) {
            if (!serviceTask || assetId != null) {
                throw ApiException.validation("plannedStart", "required");
            }
            plannedStart = existing.plannedStart();
        }
        boolean requiresApproval = request.requiresApproval() != null ? request.requiresApproval() : existing.requiresApproval();
        UUID approverId = requiresApproval
                ? (request.approverId() != null ? request.approverId() : existing.approverId())
                : null;

        // Замовник: у проєкті із замовником — порожньо (показується замовник проєкту)
        UUID storedCustomer = db.sql("select customer_id from task where id = ?").param(id)
                .query((rs, n) -> Optional.ofNullable(rs.getObject("customer_id", UUID.class))).single().orElse(null);
        boolean customerChanged = type.hasCustomer()
                && (blankToNull(request.newCustomerName()) != null || !Objects.equals(request.customerId(), existing.customerId()));
        // Головна задача послуги: замовник — замовника послуги, окремо не змінюється
        if (type.serviceTypeId() != null && customerChanged) {
            throw ApiException.validation("customerId", "from_service");
        }
        if (!actor.full() && customerChanged) {
            throw new ApiException(HttpStatus.FORBIDDEN, "assignee_dates_only", Map.of());
        }
        UUID customerId = type.serviceTypeId() != null || !type.hasCustomer() ? storedCustomer
                : customerChanged || (actor.full() && project.customerId() == null && storedCustomer == null)
                        ? services.getObject().resolveCustomer(project, request.customerId(), request.newCustomerName(),
                                storedCustomer, "task")
                        : storedCustomer;

        if (!actor.full()) {
            // Виконавець змінює лише дати своєї задачі
            boolean other = !Objects.equals(request.title().trim(), existing.title())
                    || !Objects.equals(blankToNull(request.description()), existing.description())
                    || !Objects.equals(request.assigneeId(), existing.assigneeId())
                    || !Objects.equals(serviceId, existing.serviceId())
                    || !Objects.equals(assetId, existing.assetId())
                    || requiresApproval != existing.requiresApproval()
                    || !Objects.equals(approverId, existing.approverId())
                    || !sameMaps(attributes, existing.attributes());
            if (other) {
                throw new ApiException(HttpStatus.FORBIDDEN, "assignee_dates_only", Map.of());
            }
        }
        // Послугу задачі не змінити: задача створюється для конкретної послуги
        if (existing.serviceId() != null && !Objects.equals(serviceId, existing.serviceId())) {
            throw ApiException.validation("serviceId", "immutable");
        }
        if (!Objects.equals(serviceId, existing.serviceId()) || !Objects.equals(assetId, existing.assetId())) {
            checkSubject(type, project, serviceId, assetId);
        }
        if (serviceTask && assetId != null && (!Objects.equals(assetId, existing.assetId())
                || !Objects.equals(plannedStart, existing.plannedStart())
                || !Objects.equals(request.plannedEnd(), existing.plannedEnd()))) {
            checkPlanAsset(project, assetId, existing.serviceId(), plannedStart, request.plannedEnd());
        }
        if (!Objects.equals(request.assigneeId(), existing.assigneeId())) {
            checkAssignee(project, request.assigneeId());
        }
        checkDates(plannedStart, request.plannedEnd());
        boolean inReview = "review".equals(existing.statusCategory());
        if (requiresApproval) {
            if (!existing.requiresApproval()) {
                requireReviewStatus(type);
            }
            if (approverId == null) {
                throw ApiException.validation("approverId", "required");
            }
            if (!Objects.equals(approverId, existing.approverId())) {
                checkApprover(project, approverId);
            }
        } else if (inReview && existing.requiresApproval()) {
            throw ApiException.conflict("task_in_review");
        }
        // На перевірці задача на погоджувачі: новий погоджувач — і новий виконавець
        UUID assigneeId = inReview && requiresApproval ? approverId : request.assigneeId();

        int updated = db.sql("""
                        update task
                        set title = ?, description = ?, assignee_id = ?, service_id = ?, asset_id = ?, planned_start = ?,
                            planned_end = ?, forecast_end = ?, attributes = cast(? as jsonb), requires_approval = ?,
                            approver_id = ?, customer_id = ?, version = version + 1, updated_at = now()
                        where id = ? and version = ?
                        """)
                .params(request.title().trim(), blankToNull(request.description()), assigneeId, serviceId, assetId,
                        plannedStart, request.plannedEnd(), request.forecastEnd(), json.writeValueAsString(attributes),
                        requiresApproval, approverId, customerId, id, request.version())
                .update();
        if (updated == 0) {
            throw ApiException.conflict("stale_version");
        }
        TaskView saved = get(id);
        Map<String, Object> changes = changes(existing, saved);
        if (!changes.isEmpty()) {
            history(id, "update", changes);
        }
        if (requiresApproval && existing.approverId() != null && !Objects.equals(approverId, existing.approverId())) {
            propagateApprover(saved, existing.approverId());
        }
        // Задача послуги: планові дати послуги — з календаря (задачі з обладнанням) або з головної задачі
        if (saved.serviceId() != null && (!Objects.equals(existing.plannedStart(), saved.plannedStart())
                || !Objects.equals(existing.plannedEnd(), saved.plannedEnd())
                || !Objects.equals(existing.assetId(), saved.assetId()))) {
            syncServicePlanDates(saved.serviceId());
            return get(id);
        }
        return saved;
    }

    @Transactional
    public TaskView changeStatus(UUID id, TaskStatusRequest request) {
        TaskView existing = get(id);
        ProjectView project = openProject(existing.projectId());
        Actor actor = actor(project);
        boolean assignee = actor.userId() != null && actor.userId().equals(existing.assigneeId());
        boolean approver = actor.userId() != null && actor.userId().equals(existing.approverId());
        if (!actor.full() && !assignee && !approver) {
            throw forbidden();
        }
        if (request.version() != existing.version()) {
            throw ApiException.conflict("stale_version");
        }
        TaskTypeView type = types.get(existing.typeId());
        TaskStatusDefinition target = type.statuses().stream().filter(s -> s.code().equals(request.status())).findFirst()
                .orElseThrow(() -> ApiException.validation("status", "invalid_option"));
        if (target.code().equals(existing.status())) {
            return existing;
        }
        String from = existing.statusCategory();
        if (existing.requiresApproval()) {
            if ("review".equals(from)) {
                // З перевірки — лише погоджувач (або менеджер); повернення — з коментарем
                if (!approver && !actor.manage()) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "approver_only", Map.of());
                }
                if (("new".equals(target.category()) || "active".equals(target.category()))
                        && (request.comment() == null || request.comment().isBlank())) {
                    throw ApiException.validation("comment", "required");
                }
            } else if ("done".equals(target.category()) && !approver) {
                // Закриття виконавцем — на перевірку погоджувачу
                target = reviewStatus(type);
            }
        } else if ("review".equals(target.category())) {
            throw ApiException.conflict("approval_not_required");
        }
        String to = target.category();
        if (CLOSED.contains(from) && !CLOSED.contains(to) && !actor.full()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "reopen_not_allowed", Map.of());
        }
        if ("cancelled".equals(to) && !actor.full()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "cancel_not_allowed", Map.of());
        }
        // Права перевірено вище. Від імені системи: на перевірку задача переходить до погоджувача, і
        // виконавець (бурильник бачить лише свої задачі) інакше не зміг би її передати (RLS WITH CHECK)
        TaskStatusDefinition chosen = target;
        return asSystem(() -> {
            applyStatus(existing, type, project, chosen, request.closingValues(), request.comment());
            return get(id);
        });
    }

    /**
     * Перехід у статус без перевірки прав (їх перевіряє той, хто викликає): блокери, підзадачі, форма
     * закриття, фактичні дати, історія, синхронізація з послугою, правила автоматизації.
     */
    private void applyStatus(TaskView existing, TaskTypeView type, ProjectView project, TaskStatusDefinition target,
                             Map<String, Object> closingValues) {
        applyStatus(existing, type, project, target, closingValues, null);
    }

    private void applyStatus(TaskView existing, TaskTypeView type, ProjectView project, TaskStatusDefinition target,
                             Map<String, Object> closingValues, String comment) {
        UUID id = existing.id();
        String from = existing.statusCategory();
        String to = target.category();
        if (WORKING.contains(to) && existing.openBlockers() > 0) {
            throw ApiException.conflict("blocked");
        }
        Map<String, Object> closing = null;
        if ("done".equals(to) || "review".equals(to)) {
            if (type.childrenBlockClose() && existing.childrenOpen() > 0) {
                throw ApiException.conflict("open_children");
            }
            // З перевірки — форма закриття, яку заповнив виконавець
            Map<String, Object> input = closingValues == null && "review".equals(from) ? existing.closingValues() : closingValues;
            closing = validAttributes(type.closingFields(), input, "closingValues");
        }

        // На перевірку — до погоджувача; повернення з перевірки — до того, хто виконав
        UUID assignee = existing.assigneeId();
        UUID performer = existing.performerId();
        UUID approverId = existing.approverId();
        if (existing.requiresApproval() && "review".equals(to) && !"review".equals(from)) {
            if (approverId == null) {
                approverId = defaultApprover(existing.typeId(), project, existing.assetId(), existing.workShiftId(), existing.id());
            }
            // Без погоджувача (на проєкті немає супервайзера) задача лишається на виконавці: перевіряє замовник / менеджер
            if (approverId != null) {
                // Виконавець — поточний (якщо задача не в погоджувача після повернення з «виконано»), інакше попередній
                if (existing.assigneeId() != null && !existing.assigneeId().equals(approverId)) {
                    performer = existing.assigneeId();
                } else if (performer == null) {
                    performer = currentUserId();
                }
                assignee = approverId;
            }
        } else if (existing.requiresApproval() && ("review".equals(from) || "done".equals(from))
                && ("new".equals(to) || "active".equals(to)) && performer != null) {
            // Повернуто з перевірки або знову відкрито — задача до того, хто виконав
            assignee = performer;
        }

        String actualStart = WORKING.contains(to) ? "coalesce(actual_start, now())" : "actual_start";
        String actualEnd = "done".equals(to) || "cancelled".equals(to) ? "now()" : "null";
        List<Object> params = new ArrayList<>(List.of(target.code(), to));
        if (closing != null) {
            params.add(json.writeValueAsString(closing));
        }
        params.add(assignee == null ? "" : assignee.toString());
        params.add(performer == null ? "" : performer.toString());
        params.add(approverId == null ? "" : approverId.toString());
        params.add(id);
        db.sql("update task set status = ?, status_category = ?, actual_start = " + actualStart + ", actual_end = " + actualEnd
                        + ", closing_values = " + (closing != null ? "cast(? as jsonb)" : CLOSED.contains(to) ? "closing_values" : "null")
                        + ", assignee_id = cast(nullif(?, '') as uuid), performer_id = cast(nullif(?, '') as uuid)"
                        + ", approver_id = cast(nullif(?, '') as uuid), version = version + 1, updated_at = now() where id = ?")
                .params(params)
                .update();

        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", Arrays.asList(existing.status(), target.code()));
        if (closing != null && !closing.isEmpty()) {
            changes.put("closingValues", closing);
        }
        if (!Objects.equals(assignee, existing.assigneeId())) {
            changes.put("assignee", Arrays.asList(existing.assigneeName(), userName(assignee)));
        }
        if (comment != null && !comment.isBlank()) {
            changes.put("comment", comment.trim());
        }
        history(id, "status", changes);
        // Витрати задачі списуються зі складу, коли задача виконана; перевідкрита — сторно
        stock.syncTask(id);
        syncSupplyRequest(id, to);

        if (type.syncService() && existing.serviceId() != null) {
            syncService(existing, to, closing);
        }
        if (!from.equals(to)) {
            runRules(get(id), type, project, "status_category", to, 0);
        }
    }

    // ---------------------------------------------------------------- закриття проєкту

    /** Відкриті задачі проєкту (усі, від імені системи): кількість і перші 50 за номером. */
    public com.safetics.projects.ProjectDtos.OpenTasksView openTasks(UUID projectId) {
        projects.get(projectId);
        return asSystem(() -> {
            long total = db.sql("select count(*) from task where project_id = ? and status_category in ('new', 'active', 'review')")
                    .param(projectId).query(Long.class).single();
            List<com.safetics.projects.ProjectDtos.OpenTaskView> items = db.sql("""
                            select t.id, t.number, t.title, tt.code as type_code, t.status, t.status_category,
                                   au.full_name as assignee_name
                            from task t
                                     join task_type tt on tt.id = t.task_type_id
                                     left join app_user au on au.id = t.assignee_id
                            where t.project_id = ? and t.status_category in ('new', 'active', 'review')
                            order by t.number
                            limit 50
                            """)
                    .param(projectId)
                    .query((rs, n) -> new com.safetics.projects.ProjectDtos.OpenTaskView(rs.getObject("id", UUID.class),
                            rs.getLong("number"), rs.getString("title"), rs.getString("type_code"), rs.getString("status"),
                            rs.getString("status_category"), rs.getString("assignee_name")))
                    .list();
            return new com.safetics.projects.ProjectDtos.OpenTasksView(total, items);
        });
    }

    /**
     * Скасувати всі відкриті задачі проєкту (перед закриттям): перший статус категорії «скасована» типу,
     * коментар — в історію кожної; головна задача скасовує й послугу. Тип без такого статусу — пропуск.
     * Від імені системи (права перевіряє контролер: project.create).
     */
    @Transactional
    public com.safetics.projects.ProjectDtos.CancelOpenTasksResult cancelOpenTasks(UUID projectId, String comment) {
        ProjectView project = projects.get(projectId);
        return asSystem(() -> {
            int cancelled = 0;
            int skipped = 0;
            // Спершу підзадачі (більший номер), потім батьківські
            for (UUID id : db.sql("""
                            select id from task where project_id = ? and status_category in ('new', 'active', 'review')
                            order by number desc
                            """)
                    .param(projectId).query(UUID.class).list()) {
                TaskView existing = get(id);
                if (CLOSED.contains(existing.statusCategory())) {
                    continue;
                }
                TaskTypeView type = types.get(existing.typeId());
                Optional<TaskStatusDefinition> target = type.statuses().stream()
                        .filter(st -> "cancelled".equals(st.category())).findFirst();
                if (target.isEmpty()) {
                    skipped++;
                    continue;
                }
                applyStatus(existing, type, project, target.get(), null, comment.trim());
                cancelled++;
            }
            audit.record("project", projectId, "cancel_open_tasks", Map.of("cancelled", cancelled, "skipped", skipped,
                    "comment", comment.trim()));
            return new com.safetics.projects.ProjectDtos.CancelOpenTasksResult(cancelled, skipped);
        });
    }

    // ---------------------------------------------------------------- головна задача послуги

    /**
     * Головна задача нової послуги: тип — з типу послуги, ті самі дати, виконавець — заданий або
     * супервайзер проєкту; назва «тип: код послуги». Від імені системи: права на послугу вже
     * перевірено, а замовник (портал) задач не бачить. Правила типу (підзадачі) виконуються.
     */
    @Transactional
    public UUID createMainTask(ProjectView project, UUID taskTypeId, UUID serviceId, String serviceCode, UUID assigneeId,
                               LocalDate plannedStart, LocalDate plannedEnd) {
        return asSystem(() -> {
            TaskTypeView type = types.get(taskTypeId);
            if (assigneeId != null) {
                checkAssignee(project, assigneeId);
            }
            UUID assignee = assigneeId != null ? assigneeId : roleHolder("supervisor", project);
            // Спершу код послуги: у списках задач (журнал часу рапорту) назви не зливаються
            String title = serviceCode + " " + localizedName(type.name());
            TaskStatusDefinition initial = type.statuses().getFirst();
            UUID id = insertTask(project.id(), type, initial, title.length() > 300 ? title.substring(0, 300) : title, null,
                    assignee, currentUserId(), serviceId, null, null, plannedStart, plannedEnd, new LinkedHashMap<>());
            // Замовник головної задачі — замовник послуги (порожньо — замовник проєкту, як і в послузі)
            db.sql("update task set customer_id = (select customer_id from service where id = ?) where id = ?")
                    .params(serviceId, id).update();
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("type", type.code());
            details.put("title", title);
            details.put("status", initial.code());
            details.put("byService", serviceCode);
            history(id, "create", details);
            audit.record("task", id, "create", Map.of("projectId", project.id(), "serviceId", serviceId));
            runRules(get(id), type, project, "created", null, 0);
            return id;
        });
    }

    /**
     * Дія з послугою → статус головної задачі: перший статус потрібної категорії її типу. Нічого не
     * робить, якщо задача вже в цій категорії або тип такого статусу не має. Права перевіряє послуга.
     */
    @Transactional
    public void moveMainTask(UUID taskId, String category, Map<String, Object> closingValues) {
        asSystem(() -> {
            TaskView existing = get(taskId);
            if (category.equals(existing.statusCategory())) {
                return null;
            }
            TaskTypeView type = types.get(existing.typeId());
            Optional<TaskStatusDefinition> target = type.statuses().stream()
                    .filter(s -> category.equals(s.category())).findFirst();
            if (target.isEmpty()) {
                history(taskId, "automation_skipped", Map.of("reason", "no_status", "category", category));
                return null;
            }
            applyStatus(existing, type, projects.get(existing.projectId()), target.get(), closingValues);
            return null;
        });
    }

    /** Зміна послуги → дати й виконавець головної задачі, поки вона відкрита. */
    @Transactional
    public void syncMainTask(UUID taskId, LocalDate plannedStart, LocalDate plannedEnd, boolean changeAssignee,
                             UUID assigneeId) {
        asSystem(() -> {
            TaskView existing = get(taskId);
            if (CLOSED.contains(existing.statusCategory())) {
                return null;
            }
            UUID assignee = changeAssignee ? assigneeId : existing.assigneeId();
            // План. початок задачі обов'язковий: без дати в послузі лишається наявний
            LocalDate wanted = plannedStart != null ? plannedStart : existing.plannedStart();
            LocalDate start = plannedEnd != null && plannedEnd.isBefore(wanted) ? plannedEnd : wanted;
            if (Objects.equals(start, existing.plannedStart()) && Objects.equals(plannedEnd, existing.plannedEnd())
                    && Objects.equals(assignee, existing.assigneeId())) {
                return null;
            }
            if (!Objects.equals(assignee, existing.assigneeId())) {
                checkAssignee(projects.get(existing.projectId()), assignee);
            }
            db.sql("""
                            update task set planned_start = ?, planned_end = ?, assignee_id = ?, version = version + 1,
                                            updated_at = now()
                            where id = ?
                            """)
                    .params(start, plannedEnd, assignee, taskId).update();
            Map<String, Object> changes = changes(existing, get(taskId));
            if (!changes.isEmpty()) {
                changes.put("byService", existing.serviceCode());
                history(taskId, "update", changes);
            }
            return null;
        });
    }

    // ---------------------------------------------------------------- задачі обладнання й зміни

    /**
     * Задачі нової зміни за налаштуваннями типу робочої одиниці: «Чек-лист зміни» (якщо в типу є пункти
     * чек-листа) і «Змінний рапорт» (якщо увімкнено); чек-лист блокує рапорт. Виконавець — відповідальний
     * зміни, інакше супервайзер проєкту; план початку й завершення — день зміни. Від імені системи; типу задачі немає —
     * задача не створюється.
     */
    @Transactional
    public void createShiftTasks(ProjectView project, UUID assetId, String assetCode, boolean checklist, boolean report,
                                 ShiftContext shift) {
        asSystem(() -> {
            UUID assignee = shift.leadUserId() != null ? shift.leadUserId() : roleHolder("supervisor", project);
            LocalDate due = db.sql("select shift_date from work_shift where id = ?").param(shift.shiftId())
                    .query(LocalDate.class).optional().orElseGet(() -> projects.today(project));
            UUID checklistId = checklist ? shiftTask(project, "shift_checklist", assetId, assetCode, assignee, due, shift) : null;
            UUID reportId = report ? shiftTask(project, "shift_report", assetId, assetCode, assignee, due, shift) : null;
            if (checklistId != null && reportId != null) {
                db.sql("insert into task_link (company_id, from_task, to_task, kind) values (?, ?, ?, 'blocks') on conflict do nothing")
                        .params(TenantContext.requireCompanyId(), checklistId, reportId).update();
            }
            return null;
        });
    }

    private UUID shiftTask(ProjectView project, String typeCode, UUID assetId, String assetCode, UUID assignee, LocalDate due,
                           ShiftContext shift) {
        Optional<TaskTypeView> found = types.findByCode(typeCode).filter(t -> !t.archived());
        if (found.isEmpty()) {
            return null;
        }
        TaskTypeView type = found.get();
        String title = localizedName(type.name()) + ": " + assetCode + " · " + shift.label();
        if (title.length() > 300) {
            title = title.substring(0, 300);
        }
        UUID id = insertTask(project.id(), type, type.statuses().getFirst(), title, null, assignee, currentUserId(),
                null, assetId, null, due, due, new LinkedHashMap<>(), shift.shiftId(), null);
        history(id, "auto_create", Map.of("type", type.code(), "title", title, "byShift", shift.label()));
        runRules(get(id), type, project, "created", null, 1, shift);
        return id;
    }

    /**
     * Задача документа (змінний рапорт) → статус за кодом, інакше перший статус категорії. Від імені
     * системи (права перевіряє документ). Заблоковану задачу: failIfBlocked — помилка «blocked»,
     * інакше лишається як є. Закриту не чіпає. Повертає, чи статус змінено.
     */
    @Transactional
    public boolean moveToStatus(UUID taskId, String code, String category, boolean failIfBlocked) {
        return moveToStatus(taskId, code, category, failIfBlocked, false);
    }

    /** reopen — можна повернути й закриту задачу (рапорт, перевірений замовником, менеджер повертає в чернетку). */
    public boolean moveToStatus(UUID taskId, String code, String category, boolean failIfBlocked, boolean reopen) {
        return asSystem(() -> {
            TaskView existing = get(taskId);
            if (CLOSED.contains(existing.statusCategory()) && !reopen) {
                return false;
            }
            TaskTypeView type = types.get(existing.typeId());
            Optional<TaskStatusDefinition> target = type.statuses().stream().filter(s -> s.code().equals(code)).findFirst()
                    .or(() -> type.statuses().stream().filter(s -> category.equals(s.category())).findFirst());
            if (target.isEmpty() || target.get().code().equals(existing.status())) {
                return false;
            }
            String to = target.get().category();
            if (WORKING.contains(to) && existing.openBlockers() > 0) {
                if (failIfBlocked) {
                    throw ApiException.conflict("blocked");
                }
                return false;
            }
            applyStatus(existing, type, projects.get(existing.projectId()), target.get(), null);
            return true;
        });
    }

    /**
     * Задача заявки на постачання → статус заявки: виконано — «Виконано» (і частково отриману), скасовано —
     * «Скасовано», в роботі / на перевірці — «В роботі» (з «Створено»).
     */
    private void syncSupplyRequest(UUID taskId, String category) {
        String status = switch (category) {
            case "done" -> "done";
            case "cancelled" -> "cancelled";
            case "active", "review" -> "in_progress";
            default -> null;
        };
        if (status == null) {
            return;
        }
        db.sql("update supply_request set status = ?, updated_at = now() where task_id = ? and status not in ('done', 'cancelled')"
                        + ("in_progress".equals(status) ? " and status = 'created'" : ""))
                .params(status, taskId).update();
    }

    /** Тип системної задачі заявки: немає — створюється (нова, в роботі, виконано, скасовано). */
    private TaskTypeView supplyType() {
        Optional<TaskTypeView> found = types.findByCode(SUPPLY_TYPE);
        if (found.isPresent()) {
            return found.get();
        }
        Map<String, String> uk = Map.of("uk", "Заявка на постачання", "en", "Supply request");
        return types.create(new TaskTypeRequest(SUPPLY_TYPE, uk, List.of(
                new TaskStatusDefinition("new", Map.of("uk", "Нова", "en", "New"), "new", "default"),
                new TaskStatusDefinition("in_progress", Map.of("uk", "В роботі", "en", "In progress"), "active", "blue"),
                new TaskStatusDefinition("done", Map.of("uk", "Виконано", "en", "Done"), "done", "green"),
                new TaskStatusDefinition("cancelled", Map.of("uk", "Скасовано", "en", "Cancelled"), "cancelled", "default")),
                null, null, "none", false, false, null, "none", false, null, false), "system");
    }

    public static final String SUPPLY_TYPE = "supply_request";

    /** Задача заявки на постачання відповідальному (assignee порожній — комірник проєкту, інакше менеджер). */
    @Transactional
    public UUID createSupplyTask(ProjectView project, String title, String description, UUID assignee, LocalDate due) {
        return asSystem(() -> {
            TaskTypeView type = supplyType();
            if (type.archived()) {
                types.setArchived(type.id(), false);
            }
            UUID who = assignee != null ? assignee : defaultSupplyAssignee(project);
            String trimmed = title.length() > 300 ? title.substring(0, 300) : title;
            // «Потрібно до» в минулому (або раніше за сьогодні в поясі проєкту) — початок не пізніше терміну
            LocalDate start = projects.today(project);
            if (due != null && due.isBefore(start)) {
                start = due;
            }
            UUID id = insertTask(project.id(), type, type.statuses().getFirst(), trimmed, description, who, currentUserId(),
                    null, null, null, start, due, new LinkedHashMap<>());
            history(id, "create", Map.of("type", type.code(), "title", trimmed, "status", type.statuses().getFirst().code()));
            audit.record("task", id, "create", Map.of("projectId", project.id(), "bySystem", SUPPLY_TYPE));
            return id;
        });
    }

    /** Відповідальний за замовчуванням: комірник проєкту → менеджер проєкту. */
    public UUID defaultSupplyAssignee(ProjectView project) {
        UUID keeper = roleHolder("storekeeper", project);
        return keeper != null ? keeper : project.managerId();
    }

    /**
     * Задача менеджеру проєкту від системи (недостача при переміщенні): тип за кодом (general), без предмета,
     * виконавець — відповідальний менеджер проєкту (немає — супервайзер). Порожньо, якщо типу немає.
     */
    @Transactional
    public Optional<UUID> createManagerTask(ProjectView project, String typeCode, String title, String description) {
        return asSystem(() -> {
            Optional<TaskTypeView> found = types.findByCode(typeCode).filter(t -> !t.archived());
            if (found.isEmpty()) {
                return Optional.<UUID>empty();
            }
            TaskTypeView type = found.get();
            String trimmed = title.length() > 300 ? title.substring(0, 300) : title;
            UUID assignee = project.managerId() != null ? project.managerId() : roleHolder("supervisor", project);
            UUID id = insertTask(project.id(), type, type.statuses().getFirst(), trimmed, description, assignee, currentUserId(),
                    null, null, null, projects.today(project), null, new LinkedHashMap<>());
            history(id, "create", Map.of("type", type.code(), "title", trimmed, "status", type.statuses().getFirst().code()));
            audit.record("task", id, "create", Map.of("projectId", project.id(), "bySystem", typeCode));
            runRules(get(id), type, project, "created", null, 0);
            return Optional.of(id);
        });
    }

    /**
     * Задача, створена документом (непройдений чек-лист → «Сервіс»): тип за кодом, предмет —
     * обладнання, зв'язок «пов'язана» з задачею документа. Від імені системи. Порожньо, якщо типу немає.
     */
    @Transactional
    public Optional<UUID> createLinkedTask(ProjectView project, String typeCode, UUID assetId, String title,
                                           String description, Map<String, Object> attributes, UUID relatedTaskId) {
        return asSystem(() -> {
            Optional<TaskTypeView> found = types.findByCode(typeCode).filter(t -> !t.archived());
            if (found.isEmpty()) {
                return Optional.<UUID>empty();
            }
            TaskTypeView type = found.get();
            String trimmed = title.length() > 300 ? title.substring(0, 300) : title;
            UUID id = insertTask(project.id(), type, type.statuses().getFirst(), trimmed, description,
                    roleHolder("supervisor", project), currentUserId(), null, assetId, null, projects.today(project), null,
                    new LinkedHashMap<>(attributes));
            history(id, "create", Map.of("type", type.code(), "title", trimmed, "status", type.statuses().getFirst().code()));
            if (relatedTaskId != null) {
                db.sql("insert into task_link (company_id, from_task, to_task, kind) values (?, ?, ?, 'relates') on conflict do nothing")
                        .params(TenantContext.requireCompanyId(), relatedTaskId, id).update();
            }
            audit.record("task", id, "create", Map.of("projectId", project.id(), "byDocument", relatedTaskId == null ? "" : relatedTaskId));
            runRules(get(id), type, project, "created", null, 0);
            return Optional.of(id);
        });
    }

    /**
     * Зв'язки «пов'язана» задачі рапорту з задачами, на які в журналі часу записано роботу: зайві (створені
     * рапортом) прибираються, нові додаються; ручні зв'язки не чіпаються. Від імені системи: бурильник не
     * бачить задач свердловин, але пише на них час.
     */
    @Transactional
    public void syncReportLinks(UUID reportTaskId, java.util.Collection<UUID> taskIds) {
        asSystem(() -> {
            List<UUID> keep = taskIds.stream().filter(Objects::nonNull).filter(id -> !id.equals(reportTaskId)).distinct().toList();
            List<UUID> existing = db.sql("select to_task from task_link where from_task = ? and kind = 'relates' and origin = 'report'")
                    .param(reportTaskId).query(UUID.class).list();
            for (UUID stale : existing) {
                if (!keep.contains(stale)) {
                    db.sql("delete from task_link where from_task = ? and to_task = ? and kind = 'relates' and origin = 'report'")
                            .params(reportTaskId, stale).update();
                }
            }
            for (UUID taskId : keep) {
                db.sql("""
                                insert into task_link (company_id, from_task, to_task, kind, origin)
                                select ?, ?, ?, 'relates', 'report'
                                where not exists (select 1 from task_link l
                                                  where l.kind = 'relates'
                                                    and ((l.from_task = ? and l.to_task = ?) or (l.from_task = ? and l.to_task = ?)))
                                """)
                        .params(TenantContext.requireCompanyId(), reportTaskId, taskId,
                                reportTaskId, taskId, taskId, reportTaskId)
                        .update();
            }
            return null;
        });
    }

    /**
     * Задачі послуг із журналу часу рапорту: категорія «Нова» → перший статус «В роботі» (головна задача —
     * і послуга в роботу). Заблоковані й інші категорії — без змін. Від імені системи.
     */
    @Transactional
    public void startServiceTasks(java.util.Collection<UUID> taskIds) {
        List<UUID> fresh = asSystem(() -> taskIds.stream().filter(Objects::nonNull).distinct()
                .filter(id -> Boolean.TRUE.equals(db.sql(
                                "select exists (select 1 from task where id = ? and service_id is not null and status_category = 'new')")
                        .param(id).query(Boolean.class).single()))
                .toList());
        for (UUID id : fresh) {
            moveToStatus(id, null, "active", false);
        }
    }

    /** Змінився бурильник зміни: відкриті задачі зміни, що були на попередньому (або без виконавця), — на нового. */
    @Transactional
    public void reassignShiftTasks(UUID shiftId, UUID previousLead, UUID newLead) {
        if (newLead == null || newLead.equals(previousLead)) {
            return;
        }
        asSystem(() -> {
            List<UUID> ids = db.sql("""
                            select id from task
                            where work_shift_id = ? and status_category in ('new', 'active')
                              and (assignee_id is null or assignee_id = ?)
                            """)
                    .params(shiftId, previousLead).query(UUID.class).list();
            for (UUID id : ids) {
                TaskView before = get(id);
                db.sql("update task set assignee_id = ?, version = version + 1, updated_at = now() where id = ?")
                        .params(newLead, id).update();
                history(id, "update", Map.of("assignee", Arrays.asList(before.assigneeName(), get(id).assigneeName()),
                        "byShift", true));
            }
            return null;
        });
    }

    // ---------------------------------------------------------------- план обладнання (календар)

    /**
     * Запланувати послугу на обладнання (з календаря; права перевіряє календар): головна задача без
     * обладнання отримує обладнання й дати; інакше — нова задача того ж типу «… : обладнання» з тим самим
     * виконавцем і погоджувачем, пов'язана з головною.
     */
    @Transactional
    public UUID planService(ProjectView project, UUID serviceId, UUID assetId, LocalDate start, LocalDate end, String note) {
        return asSystem(() -> {
            UUID mainId = db.sql("select main_task_id from service where id = ?").param(serviceId)
                    .query((rs, n) -> Optional.ofNullable(rs.getObject("main_task_id", UUID.class))).optional()
                    .flatMap(o -> o).orElseThrow(() -> ApiException.validation("serviceId", "not_found"));
            TaskView main = get(mainId);
            UUID id;
            if (main.assetId() == null && !CLOSED.contains(main.statusCategory())) {
                db.sql("""
                                update task set asset_id = ?, planned_start = ?, planned_end = ?,
                                                description = coalesce(?, description), version = version + 1,
                                                updated_at = now()
                                where id = ?
                                """)
                        .params(assetId, start, end, blankToNull(note), mainId).update();
                Map<String, Object> changes = changes(main, get(mainId));
                changes.put("byPlan", true);
                history(mainId, "update", changes);
                id = mainId;
            } else {
                // Одна головна задача на послугу: друга смуга не створюється — наявну переносять
                throw ApiException.validation("serviceId", CLOSED.contains(main.statusCategory()) ? "service_closed" : "already_planned");
            }
            syncServicePlanDates(serviceId);
            return id;
        });
    }

    /** Змінити смугу календаря: обладнання, дати, опис задачі (версія — задачі). */
    @Transactional
    public void movePlan(UUID taskId, UUID assetId, LocalDate start, LocalDate end, String note, int version) {
        asSystem(() -> {
            TaskView existing = get(taskId);
            int updated = db.sql("""
                            update task set asset_id = ?, planned_start = ?, planned_end = ?, description = ?,
                                            version = version + 1, updated_at = now()
                            where id = ? and version = ?
                            """)
                    .params(assetId, start, end, blankToNull(note), taskId, version).update();
            if (updated == 0) {
                throw ApiException.conflict("stale_version");
            }
            Map<String, Object> changes = changes(existing, get(taskId));
            if (!changes.isEmpty()) {
                changes.put("byPlan", true);
                history(taskId, "update", changes);
            }
            syncServicePlanDates(existing.serviceId());
            return null;
        });
    }

    /** Прибрати смугу з календаря: задача лишається, без обладнання. */
    @Transactional
    public void removeFromPlan(UUID taskId) {
        asSystem(() -> {
            TaskView existing = get(taskId);
            db.sql("update task set asset_id = null, version = version + 1, updated_at = now() where id = ?")
                    .param(taskId).update();
            history(taskId, "update", Map.of("asset", Map.of("from", String.valueOf(existing.assetCode()), "to", "—"),
                    "byPlan", true));
            syncServicePlanDates(existing.serviceId());
            return null;
        });
    }

    /**
     * Планові дати послуги: є задачі з обладнанням (не скасовані) — найраніший початок і найпізніший
     * кінець; тоді й головна задача без обладнання отримує ці дати. Немає — дати головної задачі.
     */
    @Transactional
    public void syncServicePlanDates(UUID serviceId) {
        if (serviceId == null) {
            return;
        }
        asSystem(() -> {
            record Range(LocalDate start, LocalDate end) {
            }
            Range plan = db.sql("""
                            select min(planned_start) as s, max(coalesce(planned_end, planned_start)) as e
                            from task
                            where service_id = ? and asset_id is not null and status_category <> 'cancelled'
                            """)
                    .param(serviceId)
                    .query((rs, n) -> new Range(rs.getObject("s", LocalDate.class), rs.getObject("e", LocalDate.class)))
                    .single();
            Optional<UUID> mainId = db.sql("select main_task_id from service where id = ?").param(serviceId)
                    .query((rs, n) -> Optional.ofNullable(rs.getObject("main_task_id", UUID.class))).optional()
                    .flatMap(o -> o);
            Range target = plan;
            if (plan.start() == null) {
                if (mainId.isEmpty()) {
                    return null;
                }
                target = db.sql("select planned_start as s, planned_end as e from task where id = ?").param(mainId.get())
                        .query((rs, n) -> new Range(rs.getObject("s", LocalDate.class), rs.getObject("e", LocalDate.class)))
                        .single();
            } else if (mainId.isPresent()) {
                TaskView main = get(mainId.get());
                if (main.assetId() == null && !CLOSED.contains(main.statusCategory())
                        && (!Objects.equals(main.plannedStart(), plan.start()) || !Objects.equals(main.plannedEnd(), plan.end()))) {
                    db.sql("""
                                    update task set planned_start = ?, planned_end = ?, version = version + 1, updated_at = now()
                                    where id = ?
                                    """)
                            .params(plan.start(), plan.end(), main.id()).update();
                    Map<String, Object> changes = changes(main, get(main.id()));
                    changes.put("byPlan", true);
                    history(main.id(), "update", changes);
                }
            }
            Range dates = target;
            int synced = db.sql("""
                            update service set planned_start = ?, planned_end = ?, version = version + 1, updated_at = now()
                            where id = ? and status in ('planned', 'in_progress')
                              and (planned_start is distinct from ? or planned_end is distinct from ?)
                            """)
                    .params(dates.start(), dates.end(), serviceId, dates.start(), dates.end()).update();
            if (synced > 0) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("plannedStart", String.valueOf(dates.start()));
                details.put("plannedEnd", String.valueOf(dates.end()));
                details.put(plan.start() != null ? "byPlan" : "byTask", true);
                audit.record("service", serviceId, "update", details);
            }
            return null;
        });
    }

    /**
     * Обладнання задачі послуги (календар): основне обладнання, призначене на проєкт на всі дні задачі
     * (одним призначенням); план. початок обов'язковий, дати в межах проєкту.
     */
    private void checkPlanAsset(ProjectView project, UUID assetId, UUID serviceId, LocalDate start, LocalDate end) {
        if (start == null) {
            throw ApiException.validation("plannedStart", "required");
        }
        LocalDate last = end != null ? end : start;
        if (start.isBefore(project.startDate()) || (project.endDate() != null && last.isAfter(project.endDate()))) {
            throw ApiException.validation("plannedStart", "outside_project");
        }
        boolean assigned = asSystem(() -> db.sql("""
                        select exists (
                            select 1
                            from equipment_assignment ea
                                     join asset a on a.id = ea.asset_id
                                     join asset_type at on at.id = a.asset_type_id
                            where ea.asset_id = ? and ea.project_id = ? and at.category = 'primary'
                              and ea.start_date <= ? and (ea.end_date is null or ea.end_date >= ?))
                        """)
                .params(assetId, project.id(), start, last).query(Boolean.class).single());
        if (!assigned) {
            throw ApiException.validation("assetId", "not_assigned");
        }
        if (serviceId != null && !unitPerformsService(assetId, serviceId)) {
            throw ApiException.validation("assetId", "service_not_supported");
        }
    }

    /**
     * Робоча одиниця для послуги (форма послуги): дати обов'язкові й у межах проєкту, одиниця призначена
     * на проєкт на всі дні, її тип виконує тип послуги.
     */
    public void checkUnit(ProjectView project, UUID assetId, UUID serviceTypeId, LocalDate start, LocalDate end) {
        checkPlanAsset(project, assetId, null, start, end);
        boolean performs = asSystem(() -> db.sql("""
                        select exists (
                            select 1 from asset a
                                     join asset_type_service ats on ats.asset_type_id = a.asset_type_id
                            where a.id = ? and ats.service_type_id = ?)
                        """)
                .params(assetId, serviceTypeId).query(Boolean.class).single());
        if (!performs) {
            throw ApiException.validation("assetId", "service_not_supported");
        }
    }

    /** Тип робочої одиниці виконує тип послуги (основна чи додаткова). */
    public boolean unitPerformsService(UUID assetId, UUID serviceId) {
        return asSystem(() -> db.sql("""
                        select exists (
                            select 1
                            from asset a
                                     join service s on s.id = ?
                                     join asset_type_service ats on ats.asset_type_id = a.asset_type_id
                                                                and ats.service_type_id = s.service_type_id
                            where a.id = ?)
                        """)
                .params(serviceId, assetId).query(Boolean.class).single());
    }

    /**
     * Дії системи (app.system у межах транзакції): задачі видно й без task.view. Попереднє значення
     * відновлюється, тож вкладені виклики безпечні.
     */
    private <T> T asSystem(java.util.function.Supplier<T> action) {
        String previous = db.sql("select coalesce(current_setting('app.system', true), '')").query(String.class).single();
        db.sql("select set_config('app.system', 'on', true)").query(String.class).single();
        try {
            return action.get();
        } finally {
            db.sql("select set_config('app.system', ?, true)").param(previous).query(String.class).single();
        }
    }

    /** kind: blocks — ця задача блокує taskId; blocked_by — taskId блокує цю; relates. */
    @Transactional
    public TaskLinksView addLink(UUID id, UUID otherId, String kind) {
        TaskView task = get(id);
        ProjectView project = openProject(task.projectId());
        if (!actor(project).full()) {
            throw forbidden();
        }
        TaskView other = find(otherId).orElseThrow(() -> ApiException.validation("taskId", "not_found"));
        if (!other.projectId().equals(task.projectId())) {
            throw ApiException.validation("taskId", "other_project");
        }
        if (other.id().equals(id)) {
            throw ApiException.validation("taskId", "self");
        }
        UUID from;
        UUID to;
        String stored;
        switch (kind) {
            case "blocks" -> {
                from = id;
                to = otherId;
                stored = "blocks";
            }
            case "blocked_by" -> {
                from = otherId;
                to = id;
                stored = "blocks";
            }
            case "relates" -> {
                from = id;
                to = otherId;
                stored = "relates";
            }
            default -> throw ApiException.validation("kind", "invalid_option");
        }
        if ("blocks".equals(stored) && reaches(to, from)) {
            throw ApiException.validation("taskId", "cycle");
        }
        int added = db.sql("""
                        insert into task_link (company_id, from_task, to_task, kind, created_by)
                        values (?, ?, ?, ?, ?)
                        on conflict do nothing
                        """)
                .params(TenantContext.requireCompanyId(), from, to, stored, currentUserId()).update();
        if (added > 0) {
            Map<String, Object> details = Map.of("kind", kind, "task", other.number());
            history(id, "link", details);
        }
        return links(id);
    }

    @Transactional
    public TaskLinksView removeLink(UUID id, UUID linkId) {
        TaskView task = get(id);
        ProjectView project = openProject(task.projectId());
        if (!actor(project).full()) {
            throw forbidden();
        }
        int removed = db.sql("delete from task_link where id = ? and (from_task = ? or to_task = ?)")
                .params(linkId, id, id).update();
        if (removed > 0) {
            history(id, "unlink", Map.of("linkId", linkId));
        }
        return links(id);
    }

    // ---------------------------------------------------------------- автоматизація

    /** Глибина вкладених правил (підзадача теж може мати правила): далі не йдемо, щоб не зациклитися. */
    static final int MAX_RULE_DEPTH = 3;

    /**
     * Виконує правила типу для тригера: створює підзадачі, призначає їх за роллю на проєкті,
     * ставить строк і зв'язки «блокує». Працює від імені системи (права людини вже перевірено).
     */
    /** Зміна, у контексті якої створюються задачі зміни (і виконуються їхні правила): підзадачі — задачі зміни. */
    public record ShiftContext(UUID shiftId, UUID leadUserId, String label) {
    }

    private void runRules(TaskView task, TaskTypeView type, ProjectView project, String trigger, String category, int depth) {
        runRules(task, type, project, trigger, category, depth, null);
    }

    private void runRules(TaskView task, TaskTypeView type, ProjectView project, String trigger, String category, int depth,
                          ShiftContext shift) {
        List<TaskRule> rules = type.rules();
        if (rules.isEmpty() || depth >= MAX_RULE_DEPTH) {
            return;
        }
        Map<Integer, UUID> created = new LinkedHashMap<>();
        List<Long> numbers = new ArrayList<>();
        for (int i = 0; i < rules.size(); i++) {
            TaskRule rule = rules.get(i);
            if (!trigger.equals(rule.trigger()) || ("status_category".equals(trigger) && !Objects.equals(category, rule.category()))) {
                continue;
            }
            if ("create_service".equals(rule.action())) {
                runCreateService(task, i, rule);
                continue;
            }
            Optional<TaskTypeView> childType = types.findByCode(rule.taskType()).filter(t -> !t.archived());
            if (childType.isEmpty()) {
                history(task.id(), "automation_skipped", Map.of("rule", i, "reason", "type_not_found", "taskType", rule.taskType()));
                continue;
            }
            TaskTypeView ct = childType.get();
            if (ct.syncService()) {
                // Головна задача послуги створюється лише разом з послугою
                history(task.id(), "automation_skipped", Map.of("rule", i, "reason", "main_task_only", "taskType", rule.taskType()));
                continue;
            }
            UUID serviceId = "service".equals(ct.subjectKind()) ? task.serviceId() : null;
            UUID assetId = "asset".equals(ct.subjectKind()) ? task.assetId() : null;
            if (("service".equals(ct.subjectKind()) && serviceId == null) || ("asset".equals(ct.subjectKind()) && assetId == null)) {
                history(task.id(), "automation_skipped", Map.of("rule", i, "reason", "no_subject", "taskType", rule.taskType()));
                continue;
            }
            UUID assignee = "shift_lead".equals(rule.assignTo())
                    ? (shift != null && shift.leadUserId() != null ? shift.leadUserId() : roleHolder("supervisor", project))
                    : assigneeFor(rule.assignTo(), task, project);
            LocalDate due = rule.dueInDays() == null ? null : projects.today(project).plusDays(rule.dueInDays());
            String title = title(rule.title(), ct, task, shift == null ? null : shift.label());
            UUID shiftId = shift != null ? shift.shiftId() : task.workShiftId();
            UUID childId = insertTask(project.id(), ct, ct.statuses().getFirst(), title, null, assignee, task.authorId(),
                    serviceId, assetId, task.id(), null, due, new LinkedHashMap<>(), shiftId, null);
            created.put(i, childId);
            if (ct.hasCustomer()) {
                // Підзадача з «Замовник у задачі» — замовник батьківської задачі
                db.sql("update task set customer_id = (select customer_id from task where id = ?) where id = ?")
                        .params(task.id(), childId).update();
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("type", ct.code());
            details.put("title", title);
            details.put("byRule", i);
            details.put("parent", task.number());
            if (assignee == null && rule.assignTo() != null && !"none".equals(rule.assignTo())) {
                details.put("assigneeNotFound", rule.assignTo());
            }
            history(childId, "auto_create", details);
            if (rule.blockedBy() != null && created.containsKey(rule.blockedBy())) {
                db.sql("insert into task_link (company_id, from_task, to_task, kind) values (?, ?, ?, 'blocks') on conflict do nothing")
                        .params(TenantContext.requireCompanyId(), created.get(rule.blockedBy()), childId).update();
            }
            TaskView child = get(childId);
            numbers.add(child.number());
            runRules(child, ct, project, "created", null, depth + 1, shift);
        }
        if (!numbers.isEmpty()) {
            history(task.id(), "automation", Map.of("created", numbers));
        }
    }

    /**
     * Правило create_service: нова послуга з послуги задачі (тип за кодом, код + суфікс); головна задача
     * нової послуги — «пов'язана» з цією. Немає послуги в задачі, типу чи головного типу задачі — пропуск
     * із записом в історії.
     */
    private void runCreateService(TaskView task, int ruleIndex, TaskRule rule) {
        com.safetics.services.ServiceWorkflow workflow = services.getObject();
        com.safetics.services.ServiceDtos.ServiceView source = task.serviceId() == null ? null
                : asSystem(() -> workflow.get(task.serviceId()));
        UUID taskCustomer = db.sql("select customer_id from task where id = ?").param(task.id())
                .query((rs, n) -> Optional.ofNullable(rs.getObject("customer_id", UUID.class))).single().orElse(null);
        com.safetics.services.ServiceWorkflow.RuleResult result = workflow.createByRule(task.projectId(), source,
                taskCustomer, task.attributes(), rule.serviceType(), rule.codeSuffix());
        if (result.created() == null) {
            history(task.id(), "automation_skipped", Map.of("rule", ruleIndex, "reason", result.skipped(),
                    "serviceType", String.valueOf(rule.serviceType())));
            return;
        }
        Optional<com.safetics.services.ServiceWorkflow.CreatedByRule> created = Optional.of(result.created());
        UUID mainTask = created.get().mainTaskId();
        db.sql("insert into task_link (company_id, from_task, to_task, kind) values (?, ?, ?, 'relates') on conflict do nothing")
                .params(TenantContext.requireCompanyId(), task.id(), mainTask).update();
        history(task.id(), "automation", Map.of("rule", ruleIndex, "createdService", created.get().code()));
    }

    /** Виконавець підзадачі за роллю: людина з входом, яка сьогодні на проєкті на посаді з цією роллю. */
    private UUID assigneeFor(String assignTo, TaskView task, ProjectView project) {
        if (assignTo == null) {
            return null;
        }
        return switch (assignTo) {
            case "parent_assignee" -> task.assigneeId();
            case "author" -> task.authorId();
            case "supervisor", "storekeeper" -> roleHolder(assignTo, project);
            default -> null;
        };
    }

    /** Людина з входом, яка сьогодні на проєкті на посаді з цією роллю (supervisor, storekeeper). */
    private UUID roleHolder(String role, ProjectView project) {
        LocalDate today = projects.today(project);
        return db.sql("""
                        select p.user_id
                        from personnel_assignment a
                                 join personnel p on p.id = a.personnel_id
                                 join position pos on pos.id = a.position_id
                                 join membership m on m.company_id = p.company_id and m.user_id = p.user_id
                        where a.project_id = ?
                          and pos.project_role = ?
                          and p.user_id is not null
                          and m.status = 'active'
                          and a.start_date <= ?
                          and (a.end_date is null or a.end_date >= ?)
                        order by a.start_date
                        limit 1
                        """)
                .params(project.id(), role, today, today).query(UUID.class).optional().orElse(null);
    }

    /** Шаблон назви: {type}, {title}, {number}, {service}, {asset}, {shift}. Порожній — «{type}: {service або title}». */
    private static String title(String template, TaskTypeView childType, TaskView parent, String shiftLabel) {
        String typeName = localizedName(childType.name());
        String pattern = template == null || template.isBlank()
                ? "{type}: " + (parent.serviceCode() != null ? "{service}" : "{title}")
                : template;
        String result = pattern
                .replace("{type}", typeName)
                .replace("{title}", parent.title())
                .replace("{number}", "#" + parent.number())
                .replace("{service}", parent.serviceCode() == null ? "" : parent.serviceCode())
                .replace("{asset}", parent.assetCode() == null ? "" : parent.assetCode())
                .replace("{shift}", shiftLabel == null ? "" : shiftLabel)
                .trim();
        return result.length() > 300 ? result.substring(0, 300) : result.isEmpty() ? typeName : result;
    }

    /** Назва мовою запиту (заголовок Accept-Language; без нього — англійська), інакше першою наявною. */
    public static String localizedName(Map<String, String> name) {
        String value = name.get(language());
        if (value == null || value.isBlank()) {
            value = name.getOrDefault("en", name.values().stream().findFirst().orElse(""));
        }
        return value;
    }

    /** Мова запиту: перша з Accept-Language, без нього — en. */
    static String language() {
        if (org.springframework.web.context.request.RequestContextHolder.getRequestAttributes()
                instanceof org.springframework.web.context.request.ServletRequestAttributes attributes) {
            String header = attributes.getRequest().getHeader("Accept-Language");
            if (header != null && !header.isBlank()) {
                try {
                    List<java.util.Locale.LanguageRange> ranges = java.util.Locale.LanguageRange.parse(header);
                    if (!ranges.isEmpty()) {
                        return ranges.getFirst().getRange().split("-")[0].toLowerCase(java.util.Locale.ROOT);
                    }
                } catch (IllegalArgumentException ignored) {
                    // неправильний заголовок — англійська
                }
            }
        }
        return "en";
    }

    /** Підтвердження нової задачі; null — як у типу, погоджувач за замовчуванням. */
    private record Approval(boolean required, UUID approverId) {
    }

    private UUID insertTask(UUID projectId, TaskTypeView type, TaskStatusDefinition status, String title, String description,
                            UUID assigneeId, UUID authorId, UUID serviceId, UUID assetId, UUID parentId,
                            LocalDate plannedStart, LocalDate plannedEnd, Map<String, Object> attributes) {
        return insertTask(projectId, type, status, title, description, assigneeId, authorId, serviceId, assetId, parentId,
                plannedStart, plannedEnd, attributes, null, null);
    }

    /**
     * Нова задача. План. початок порожній — дата зміни (задачі зміни) або сьогодні на проєкті, але не пізніше
     * план. завершення. Підтвердження порожнє — як у типу, погоджувач — за замовчуванням.
     */
    private UUID insertTask(UUID projectId, TaskTypeView type, TaskStatusDefinition status, String title, String description,
                            UUID assigneeId, UUID authorId, UUID serviceId, UUID assetId, UUID parentId,
                            LocalDate plannedStart, LocalDate plannedEnd, Map<String, Object> attributes, UUID workShiftId,
                            Approval approval) {
        UUID companyId = TenantContext.requireCompanyId();
        ProjectView project = projects.get(projectId);
        LocalDate start = plannedStart;
        if (start == null) {
            start = workShiftId == null ? null
                    : db.sql("select shift_date from work_shift where id = ?").param(workShiftId)
                            .query(LocalDate.class).optional().orElse(null);
            if (start == null) {
                start = projects.today(project);
            }
            if (plannedEnd != null && plannedEnd.isBefore(start)) {
                start = plannedEnd;
            }
        }
        UUID subjectAsset = "asset".equals(type.subjectKind()) ? assetId : null;
        Approval effective = approval != null ? approval
                : new Approval(type.requiresApproval(),
                        type.requiresApproval() ? defaultApprover(type.id(), project, subjectAsset, workShiftId, null) : null);
        long number = db.sql("""
                        insert into task_counter (company_id, last_number) values (?, 1)
                        on conflict (company_id) do update set last_number = task_counter.last_number + 1
                        returning last_number
                        """)
                .param(companyId).query(Long.class).single();
        return db.sql("""
                        insert into task (company_id, project_id, task_type_id, number, title, description, status,
                                          status_category, assignee_id, author_id, service_id, asset_id, parent_id,
                                          planned_start, planned_end, attributes, work_shift_id, requires_approval, approver_id)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?, ?)
                        returning id
                        """)
                .params(companyId, projectId, type.id(), number, title, description, status.code(), status.category(),
                        assigneeId, authorId,
                        "service".equals(type.subjectKind()) ? serviceId : null,
                        "service".equals(type.subjectKind()) ? assetId : subjectAsset,
                        parentId, start, plannedEnd, json.writeValueAsString(attributes), workShiftId,
                        effective.required(), effective.approverId())
                .query(UUID.class).single();
    }

    /**
     * Погоджувач за замовчуванням: з останньої задачі того ж типу на проєкті (для задач обладнання чи зміни —
     * на тому ж обладнанні), інакше супервайзер проєкту.
     */
    private UUID defaultApprover(UUID typeId, ProjectView project, UUID assetId, UUID workShiftId, UUID exceptTaskId) {
        UUID asset = assetId != null ? assetId : workShiftId == null ? null
                : db.sql("select asset_id from work_shift where id = ?").param(workShiftId).query(UUID.class).optional().orElse(null);
        Optional<UUID> previous = db.sql("""
                        select t.approver_id
                        from task t
                                 left join work_shift ws on ws.id = t.work_shift_id
                        where t.task_type_id = :type and t.project_id = :project and t.approver_id is not null
                          and t.id <> coalesce(cast(:except as uuid), '00000000-0000-0000-0000-000000000000')
                          and (cast(:asset as uuid) is null or coalesce(t.asset_id, ws.asset_id) = cast(:asset as uuid))
                        order by t.number desc
                        limit 1
                        """)
                .param("type", typeId).param("project", project.id()).param("except", exceptTaskId).param("asset", asset)
                .query(UUID.class).optional();
        return previous.orElseGet(() -> roleHolder("supervisor", project));
    }

    /**
     * Новий погоджувач — і в наступних ще не поданих задачах того ж типу (на тому ж обладнанні), де був
     * попередній: зміни за період створюються наперед і копіюють погоджувача з попередньої задачі.
     */
    private void propagateApprover(TaskView task, UUID previousApprover) {
        asSystem(() -> {
            List<UUID> ids = db.sql("""
                            select t.id
                            from task t
                                     left join work_shift ws on ws.id = t.work_shift_id
                                     cross join (select coalesce(c.asset_id, cws.asset_id) as asset, c.number
                                                 from task c left join work_shift cws on cws.id = c.work_shift_id
                                                 where c.id = :task) cur
                            where t.task_type_id = :type and t.project_id = :project and t.id <> :task
                              and t.number > cur.number and t.approver_id = :previous
                              and t.status_category in ('new', 'active')
                              and (cur.asset is null or coalesce(t.asset_id, ws.asset_id) = cur.asset)
                            """)
                    .param("task", task.id()).param("type", task.typeId()).param("project", task.projectId())
                    .param("previous", previousApprover).query(UUID.class).list();
            for (UUID other : ids) {
                db.sql("update task set approver_id = ?, version = version + 1, updated_at = now() where id = ?")
                        .params(task.approverId(), other).update();
                history(other, "update", Map.of("approver", Arrays.asList(userName(previousApprover), task.approverName()),
                        "byTask", task.number()));
            }
            return null;
        });
    }

    /** Перший статус категорії «На перевірці»; без нього підтвердження неможливе. */
    private static TaskStatusDefinition reviewStatus(TaskTypeView type) {
        return type.statuses().stream().filter(s -> "review".equals(s.category())).findFirst()
                .orElseThrow(() -> ApiException.conflict("review_status_required"));
    }

    private static void requireReviewStatus(TaskTypeView type) {
        if (type.statuses().stream().noneMatch(s -> "review".equals(s.category()))) {
            throw ApiException.validation("requiresApproval", "review_status_required");
        }
    }

    private String userName(UUID userId) {
        return userId == null ? null
                : db.sql("select full_name from app_user where id = ?").param(userId).query(String.class).optional().orElse(null);
    }

    /**
     * Погоджувач: учасник компанії, який бачить проєкт (як виконавець), або представник замовника проєкту з
     * входом у портал. Від імені системи: супервайзер не бачить контактних осіб замовника.
     */
    private void checkApprover(ProjectView project, UUID approverId) {
        Boolean client = asSystem(() -> db.sql("""
                        select exists (
                            select 1
                            from customer_contact cc
                                     join project p on p.customer_id = cc.customer_id
                                     join membership m on m.company_id = cc.company_id and m.user_id = cc.user_id
                                     join role r on r.id = m.role_id
                            where p.id = :project and cc.user_id = :user and cc.archived_at is null
                              and m.status = 'active' and r.base_code = 'client_rep')
                        """)
                .param("project", project.id()).param("user", approverId).query(Boolean.class).single());
        if (Boolean.TRUE.equals(client)) {
            return;
        }
        try {
            checkAssignee(project, approverId);
        } catch (ApiException e) {
            throw ApiException.validation("approverId", "no_project_access");
        }
    }

    /** Погоджувач задачі — працівник підрядника (не портал замовника). Порожньо, якщо погоджувача немає. */
    public Optional<Boolean> approverIsContractor(UUID taskId) {
        return asSystem(() -> db.sql("""
                        select r.base_code not in ('client_rep', 'client_manager')
                        from task t
                                 join membership m on m.company_id = t.company_id and m.user_id = t.approver_id
                                 join role r on r.id = m.role_id
                        where t.id = ? and t.requires_approval
                        """)
                .param(taskId).query(Boolean.class).optional());
    }

    // ---------------------------------------------------------------- правила

    /**
     * Задача → послуга: в роботі → in_progress, завершено → completed; форма закриття → поля послуги.
     * Лише головна задача: скасовано → послуга скасована, повернення з done / cancelled повертає й послугу.
     */
    private void syncService(TaskView task, String category, Map<String, Object> closing) {
        UUID serviceId = task.serviceId();
        boolean main = Boolean.TRUE.equals(db.sql("select coalesce(main_task_id = ?, false) from service where id = ?")
                .params(task.id(), serviceId).query(Boolean.class).optional().orElse(false));
        if (main) {
            switch (category) {
                case "cancelled" -> {
                    String reason = cancelReason(task.number());
                    int cancelled = db.sql("""
                                    update service set status = 'cancelled', cancel_reason = ?, version = version + 1,
                                                       updated_at = now()
                                    where id = ? and status in ('planned', 'in_progress')
                                    """)
                            .params(reason, serviceId).update();
                    if (cancelled > 0) {
                        audit.record("service", serviceId, "status", Map.of("to", "cancelled", "byTask", true, "reason", reason));
                    }
                }
                case "new" -> {
                    int reopened = db.sql("""
                                    update service set status = 'planned', cancel_reason = null, actual_end = null,
                                                       version = version + 1, updated_at = now()
                                    where id = ? and status in ('cancelled', 'completed')
                                    """)
                            .param(serviceId).update();
                    if (reopened > 0) {
                        audit.record("service", serviceId, "status", Map.of("to", "planned", "byTask", true));
                    }
                }
                case "active" -> {
                    int reopened = db.sql("""
                                    update service set status = 'in_progress', cancel_reason = null, actual_end = null,
                                                       actual_start = coalesce(actual_start, now()), version = version + 1,
                                                       updated_at = now()
                                    where id = ? and status in ('cancelled', 'completed')
                                    """)
                            .param(serviceId).update();
                    if (reopened > 0) {
                        audit.record("service", serviceId, "status", Map.of("to", "in_progress", "byTask", true));
                    }
                }
                default -> {
                    // done — нижче, як для будь-якої задачі, що синхронізує послугу
                }
            }
        }
        if ("active".equals(category) || "done".equals(category)) {
            int started = db.sql("""
                            update service set status = 'in_progress', actual_start = coalesce(actual_start, now()),
                                               version = version + 1, updated_at = now()
                            where id = ? and status = 'planned'
                            """)
                    .param(serviceId).update();
            if (started > 0) {
                audit.record("service", serviceId, "status", Map.of("from", "planned", "to", "in_progress", "byTask", true));
            }
        }
        if ("done".equals(category)) {
            Map<String, Object> merge = new LinkedHashMap<>();
            if (closing != null && !closing.isEmpty()) {
                List<String> keys = db.sql("""
                                select f ->> 'key'
                                from service s join service_type st on st.id = s.service_type_id,
                                     jsonb_array_elements(st.fields) f
                                where s.id = ?
                                """)
                        .param(serviceId).query(String.class).list();
                closing.forEach((key, value) -> {
                    if (keys.contains(key)) {
                        merge.put(key, value);
                    }
                });
            }
            int completed = db.sql("""
                            update service set status = 'completed', actual_end = now(),
                                               attributes = attributes || cast(? as jsonb), version = version + 1,
                                               updated_at = now()
                            where id = ? and status = 'in_progress'
                            """)
                    .params(json.writeValueAsString(merge), serviceId).update();
            if (completed > 0) {
                audit.record("service", serviceId, "status",
                        Map.of("from", "in_progress", "to", "completed", "byTask", true, "attributes", merge));
            }
        }
    }

    /** Причина скасування послуги мовою запиту. */
    private static String cancelReason(long number) {
        return switch (language()) {
            case "uk" -> "Задачу #" + number + " скасовано";
            case "pt" -> "Tarefa #" + number + " cancelada";
            default -> "Task #" + number + " cancelled";
        };
    }

    /** Чи можна дійти від start до target по зв'язках «блокує» (перевірка циклу). */
    private boolean reaches(UUID start, UUID target) {
        return Boolean.TRUE.equals(db.sql("""
                        with recursive chain(id) as (
                            select cast(:start as uuid)
                            union
                            select l.to_task from task_link l join chain c on l.from_task = c.id where l.kind = 'blocks'
                        )
                        select exists (select 1 from chain where id = cast(:target as uuid))
                        """)
                .param("start", start).param("target", target).query(Boolean.class).single());
    }

    private void checkSubject(TaskTypeView type, ProjectView project, UUID serviceId, UUID assetId) {
        switch (type.subjectKind()) {
            case "service" -> {
                if (serviceId == null) {
                    throw ApiException.validation("serviceId", "required");
                }
                UUID serviceProject = db.sql("select project_id from service where id = ?").param(serviceId)
                        .query(UUID.class).optional()
                        .orElseThrow(() -> ApiException.validation("serviceId", "not_found"));
                if (!serviceProject.equals(project.id())) {
                    throw ApiException.validation("serviceId", "other_project");
                }
            }
            case "asset" -> {
                if (assetId == null) {
                    throw ApiException.validation("assetId", "required");
                }
                Long found = db.sql("select count(*) from asset where id = ? and archived_at is null").param(assetId)
                        .query(Long.class).single();
                if (found == 0) {
                    throw ApiException.validation("assetId", "not_found");
                }
            }
            default -> {
                // без предмета
            }
        }
    }

    /** Виконавець — активний учасник компанії (не портал), який бачить проєкт. */
    private void checkAssignee(ProjectView project, UUID assigneeId) {
        if (assigneeId == null) {
            return;
        }
        Boolean ok = db.sql("""
                        select exists (
                            select 1
                            from membership m
                                     join role r on r.id = m.role_id
                            where m.company_id = app_company_id()
                              and m.user_id = :user
                              and m.status = 'active'
                              and r.base_code not in ('client_rep', 'client_manager')
                              and (exists (select 1 from role_permission rp
                                           where rp.role_id = m.role_id and rp.permission_code = 'project.access_all')
                                   or exists (select 1 from project_access pa
                                              where pa.project_id = :project and pa.user_id = :user)))
                        """)
                .param("user", assigneeId).param("project", project.id()).query(Boolean.class).single();
        if (!Boolean.TRUE.equals(ok)) {
            throw ApiException.validation("assigneeId", "no_project_access");
        }
    }

    private Actor actor(ProjectView project) {
        Set<String> authorities = new LinkedHashSet<>();
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null) {
            for (GrantedAuthority authority : authentication.getAuthorities()) {
                authorities.add(authority.getAuthority());
            }
        }
        return new Actor(authorities.contains("project.manage"), roles.isSupervisor(project), currentUserId());
    }

    private ProjectView openProject(UUID projectId) {
        ProjectView project = projects.get(projectId);
        if ("closed".equals(project.status())) {
            throw ApiException.conflict("project_closed");
        }
        return project;
    }

    private void history(UUID taskId, String action, Map<String, Object> changes) {
        db.sql("insert into task_history (company_id, task_id, user_id, action, changes) values (?, ?, ?, ?, cast(? as jsonb))")
                .params(TenantContext.requireCompanyId(), taskId, currentUserId(), action,
                        changes == null ? null : json.writeValueAsString(changes))
                .update();
    }

    private static void appendFilter(Filter filter, StringBuilder where, List<Object> params) {
        if (filter.category() != null && !filter.category().isBlank()) {
            if ("open".equals(filter.category())) {
                where.append(" and t.status_category in ('new', 'active', 'review')");
            } else {
                where.append(" and t.status_category = ?");
                params.add(filter.category());
            }
        }
        if (filter.assigneeId() != null) {
            where.append(" and t.assignee_id = ?");
            params.add(filter.assigneeId());
        }
        if (filter.typeId() != null) {
            where.append(" and t.task_type_id = ?");
            params.add(filter.typeId());
        }
        if (filter.serviceId() != null) {
            where.append(" and t.service_id = ?");
            params.add(filter.serviceId());
        }
    }

    private static void checkDates(LocalDate start, LocalDate end) {
        if (start != null && end != null && end.isBefore(start)) {
            throw ApiException.validation("plannedEnd", "before_start");
        }
    }

    private static Map<String, Object> validAttributes(List<FieldDefinition> fields, Map<String, Object> input, String prefix) {
        AttributeValidator.Result result = AttributeValidator.validate(fields, input == null ? Map.of() : input);
        if (!result.isValid()) {
            Map<String, String> errors = new LinkedHashMap<>();
            result.errors().forEach((key, code) -> errors.put(prefix + "." + key, code));
            throw ApiException.validation(errors);
        }
        return new LinkedHashMap<>(result.values());
    }

    private static boolean sameMaps(Map<String, Object> a, Map<String, Object> b) {
        Set<String> keys = new LinkedHashSet<>(a.keySet());
        keys.addAll(b.keySet());
        return keys.stream().allMatch(k -> same(a.get(k), b.get(k)));
    }

    private static boolean same(Object a, Object b) {
        if (a instanceof Number && b instanceof Number) {
            return new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString())) == 0;
        }
        return Objects.equals(a, b);
    }

    private static Map<String, Object> changes(TaskView before, TaskView after) {
        Map<String, Object> changes = new LinkedHashMap<>();
        compare(changes, "title", before.title(), after.title());
        compare(changes, "description", before.description(), after.description());
        compare(changes, "assignee", before.assigneeName(), after.assigneeName());
        compare(changes, "service", before.serviceCode(), after.serviceCode());
        compare(changes, "asset", before.assetCode(), after.assetCode());
        compare(changes, "plannedStart", before.plannedStart(), after.plannedStart());
        compare(changes, "plannedEnd", before.plannedEnd(), after.plannedEnd());
        compare(changes, "forecastEnd", before.forecastEnd(), after.forecastEnd());
        compare(changes, "requiresApproval", before.requiresApproval(), after.requiresApproval());
        compare(changes, "approver", before.approverName(), after.approverName());
        Set<String> keys = new LinkedHashSet<>(before.attributes().keySet());
        keys.addAll(after.attributes().keySet());
        for (String key : keys) {
            compare(changes, "attributes." + key, before.attributes().get(key), after.attributes().get(key));
        }
        return changes;
    }

    private static void compare(Map<String, Object> changes, String key, Object before, Object after) {
        if (!same(before, after)) {
            changes.put(key, Arrays.asList(before == null ? null : before.toString(), after == null ? null : after.toString()));
        }
    }

    private List<TaskRef> refs(String sql, UUID id) {
        return db.sql(sql).param(id).query(TaskWorkflow::ref).list();
    }

    private static TaskRef ref(ResultSet rs, int n) throws SQLException {
        return new TaskRef(rs.getObject("link_id", UUID.class), rs.getObject("id", UUID.class), rs.getLong("number"),
                rs.getString("title"), rs.getString("status"), rs.getString("status_category"));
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

    private TaskView map(ResultSet rs, int rowNum) throws SQLException {
        Long parentNumber = rs.getObject("parent_number") == null ? null : rs.getLong("parent_number");
        return new TaskView(
                rs.getObject("id", UUID.class),
                rs.getLong("number"),
                rs.getObject("project_id", UUID.class),
                rs.getString("project_code"),
                rs.getObject("task_type_id", UUID.class),
                rs.getString("type_code"),
                rs.getString("title"),
                rs.getString("description"),
                rs.getString("status"),
                rs.getString("status_category"),
                rs.getObject("assignee_id", UUID.class),
                rs.getString("assignee_name"),
                rs.getBoolean("requires_approval"),
                rs.getObject("approver_id", UUID.class),
                rs.getString("approver_name"),
                rs.getObject("performer_id", UUID.class),
                rs.getString("performer_name"),
                rs.getObject("author_id", UUID.class),
                rs.getString("author_name"),
                rs.getObject("service_id", UUID.class),
                rs.getString("service_code"),
                rs.getObject("asset_id", UUID.class),
                rs.getString("asset_code"),
                rs.getObject("parent_id", UUID.class),
                parentNumber,
                rs.getObject("work_shift_id", UUID.class),
                rs.getObject("planned_start", LocalDate.class),
                rs.getObject("planned_end", LocalDate.class),
                rs.getObject("forecast_end", LocalDate.class),
                rs.getObject("actual_start", OffsetDateTime.class),
                rs.getObject("actual_end", OffsetDateTime.class),
                json.readValue(rs.getString("attributes"), MAP),
                rs.getString("closing_values") == null ? null : json.readValue(rs.getString("closing_values"), MAP),
                rs.getInt("open_blockers"),
                rs.getInt("children_total"),
                rs.getInt("children_open"),
                rs.getInt("version"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("customer_id", UUID.class),
                rs.getString("customer_name"));
    }
}
