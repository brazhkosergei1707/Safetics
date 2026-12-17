package com.safetics.core.auth;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.safetics.core.audit.AuditService;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Користувачі компанії (облікові записи з членством): список усіх людей з входом, картка (ім'я, проєкти з доступом),
 * додати, змінити роль, вимкнути, відновити. staff.manage. Правило «не більше прав, ніж маєш сам» — і для ролі, яку забирають, і для нової.
 * Ролі порталу замовника керуються через контактних осіб, тут вони лише показуються.
 */
@RestController
@RequestMapping("/api/v1/users")
@Tag(name = "users")
@PreAuthorize("hasAnyAuthority('staff.manage', 'personnel.manage')")
public class UserController {

    /**
     * Людина з входом. portal — основна роль порталу замовника (змінюється через контактну особу); kind — вид
     * основної ролі (office / worker / portal); extraRoles — додаткові ролі; allProjects — «Усі проєкти»;
     * projects — скільки проєктів з окремим доступом; position — посада виконавця; customerName — замовник.
     */
    public record CompanyUserView(
            @NotNull UUID userId,
            @NotNull String fullName,
            String phone,
            @NotNull String role,
            @NotNull @Schema(allowableValues = {"active", "invited", "disabled"}) String status,
            @NotNull boolean portal,
            @NotNull @Schema(allowableValues = {"office", "worker", "portal"}) String kind,
            @NotNull List<String> extraRoles,
            @NotNull boolean allProjects,
            @NotNull long projects,
            Map<String, String> position,
            String customerName,
            @NotNull java.time.OffsetDateTime createdAt,
            @NotNull @Schema(allowableValues = {"ok", "no_phone", "no_password", "disabled"}) String login,
            UUID personnelId,
            UUID positionId,
            String employmentType,
            String organization,
            String notes) {
    }

    /** Ім'я й профіль (посада, тип зайнятості, організація, примітки). */
    public record UserUpdateRequest(@NotBlank String fullName, UUID positionId, String employmentType, String organization,
                                    String notes) {
    }

    public record UserProjectView(
            @NotNull UUID projectId,
            @NotNull String code,
            @NotNull String name,
            @NotNull String status,
            String grantedByName,
            @NotNull java.time.OffsetDateTime grantedAt) {
    }

    public record UserProjectRequest(@NotNull UUID projectId) {
    }

    /**
     * Нова людина: телефон і пароль необов'язкові (без них людина не входить), роль — будь-яка, крім порталу
     * (не ширша за власні права), профіль — посада, тип зайнятості, організація, примітки.
     */
    public record AddUserRequest(String phone, @NotBlank String fullName, @NotBlank String role, String password,
                                 UUID positionId, String employmentType, String organization, String notes,
                                 UUID customerId) {
    }

    /** Відкрити вхід: телефон (якщо його ще немає) і / або пароль. */
    public record UserLoginRequest(String phone, String password) {
    }

    public record ChangeRoleRequest(@NotBlank String role) {
    }

    private final JdbcClient db;
    private final AccountService accounts;
    private final AuditService audit;
    private final tools.jackson.databind.json.JsonMapper json;
    private final com.safetics.projects.ProjectAccessService access;
    private final com.safetics.personnel.PersonnelService people;

    public UserController(JdbcClient db, AccountService accounts, AuditService audit, tools.jackson.databind.json.JsonMapper json,
                          com.safetics.projects.ProjectAccessService access, com.safetics.personnel.PersonnelService people) {
        this.db = db;
        this.accounts = accounts;
        this.audit = audit;
        this.json = json;
        this.access = access;
        this.people = people;
    }

    /** Усі люди з входом: офіс, виконавці, представники замовника. */
    @GetMapping
    public List<CompanyUserView> list() {
        return db.sql(SELECT + " order by m.status, u.full_name").query(this::map).list();
    }

    @GetMapping("/{userId}")
    public CompanyUserView one(@PathVariable("userId") UUID userId) {
        return get(userId);
    }

    /** Ім'я (обліковий запис спільний для компаній) і профіль людини; чужу картку — не ширшу за власні права. */
    @PutMapping("/{userId}")
    @Transactional
    public CompanyUserView update(@PathVariable("userId") UUID userId, @Valid @RequestBody UserUpdateRequest request) {
        CompanyUserView user = get(userId);
        if (!userId.equals(TenantContext.current().map(TenantContext.Tenant::userId).orElse(null))) {
            accounts.requireNotMoreThanOwn(user.role());
        }
        String name = request.fullName().trim();
        if (name.length() > 200) {
            throw ApiException.validation("fullName", "too_long");
        }
        db.sql("update app_user set full_name = ? where id = ?").params(name, userId).update();
        if (!user.portal()) {
            people.saveProfile(userId, name, new com.safetics.personnel.PersonnelService.Profile(request.positionId(),
                    request.employmentType(), request.organization(), request.notes()));
        }
        if (!name.equals(user.fullName())) {
            audit.record("user", userId, "rename", Map.of("before", user.fullName(), "after", name));
        }
        return get(userId);
    }

    /** Телефон (якщо його ще немає) і пароль: людина зможе входити. Себе — ні; права — не більші за власні. */
    @PutMapping("/{userId}/login")
    @Transactional
    public CompanyUserView setLogin(@PathVariable("userId") UUID userId, @Valid @RequestBody UserLoginRequest request) {
        CompanyUserView user = editable(userId);
        accounts.requireNotMoreThanOwn(user.role());
        people.setLogin(userId, request.phone(), request.password());
        return get(userId);
    }

    // ---------------------------------------------------------------- проєкти людини

    @GetMapping("/{userId}/projects")
    public List<UserProjectView> projects(@PathVariable("userId") UUID userId) {
        get(userId);
        return db.sql("""
                        select p.id, p.code, p.name, p.status, g.full_name as granted_by_name, pa.created_at
                        from project_access pa
                                 join project p on p.id = pa.project_id
                                 left join app_user g on g.id = pa.granted_by
                        where pa.company_id = app_company_id() and pa.user_id = ?
                        order by p.code
                        """)
                .param(userId)
                .query((rs, n) -> new UserProjectView(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                        rs.getString("status"), rs.getString("granted_by_name"),
                        rs.getObject("created_at", java.time.OffsetDateTime.class)))
                .list();
    }

    @PostMapping("/{userId}/projects")
    @Transactional
    public List<UserProjectView> addProject(@PathVariable("userId") UUID userId, @Valid @RequestBody UserProjectRequest request) {
        get(userId);
        access.grant(request.projectId(), userId);
        return projects(userId);
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/{userId}/projects/{projectId}")
    @Transactional
    public List<UserProjectView> removeProject(@PathVariable("userId") UUID userId, @PathVariable("projectId") UUID projectId) {
        get(userId);
        access.revoke(projectId, userId);
        return projects(userId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public CompanyUserView add(@Valid @RequestBody AddUserRequest request) {
        UUID userId = people.createPerson(request.fullName(), request.phone(), request.password(), request.role(),
                new com.safetics.personnel.PersonnelService.Profile(request.positionId(), request.employmentType(),
                        request.organization(), request.notes()), request.customerId());
        return get(userId);
    }

    @PutMapping("/{userId}/role")
    @Transactional
    public CompanyUserView changeRole(@PathVariable("userId") UUID userId, @Valid @RequestBody ChangeRoleRequest request) {
        CompanyUserView user = editable(userId);
        requireSameKind(request.role(), user.portal());
        accounts.requireNotMoreThanOwn(user.role());
        accounts.requireNotMoreThanOwn(request.role());
        withLastAdminCheck(() -> db.sql("""
                        update membership set role_id = (select id from role where code = ? and company_id = ?)
                        where company_id = ? and user_id = ?
                        """)
                .params(request.role(), TenantContext.requireCompanyId(), TenantContext.requireCompanyId(), userId)
                .update());
        audit.record("user", userId, "change_role", Map.of("before", user.role(), "after", request.role()));
        return get(userId);
    }

    @PostMapping("/{userId}/disable")
    @Transactional
    public CompanyUserView disable(@PathVariable("userId") UUID userId) {
        CompanyUserView user = editable(userId);
        accounts.requireNotMoreThanOwn(user.role());
        withLastAdminCheck(() -> {
            accounts.disable(userId);
            return 1;
        });
        audit.record("user", userId, "disable", null);
        return get(userId);
    }

    @PostMapping("/{userId}/enable")
    @Transactional
    public CompanyUserView enable(@PathVariable("userId") UUID userId) {
        CompanyUserView user = editable(userId);
        accounts.requireNotMoreThanOwn(user.role());
        db.sql("update membership set status = 'active' where company_id = ? and user_id = ?")
                .params(TenantContext.requireCompanyId(), userId).update();
        audit.record("user", userId, "enable", null);
        return get(userId);
    }

    // ---------------------------------------------------------------- допоміжне

    private static final String SELECT = """
            select u.id, u.full_name, u.phone, r.code as role, r.base_code, m.status, m.created_at,
                   u.password_hash is not null as has_password, pe.id as personnel_id, pe.position_id, pe.employment_type,
                   pe.organization, pe.notes,
                   member_all_projects(m.company_id, m.user_id) as all_projects,
                   coalesce((select array_agg(r2.code order by r2.code)
                             from membership_role mr join role r2 on r2.id = mr.role_id
                             where mr.company_id = m.company_id and mr.user_id = m.user_id), '{}') as extra_roles,
                   (select count(*) from project_access pa where pa.company_id = m.company_id and pa.user_id = m.user_id) as projects,
                   (select pos.name from personnel pe join position pos on pos.id = pe.position_id
                    where pe.company_id = m.company_id and pe.user_id = m.user_id limit 1) as position,
                   (select string_agg(c.name, ', ' order by c.name) from customer_contact cc join customer c on c.id = cc.customer_id
                    where cc.company_id = m.company_id and cc.user_id = m.user_id and cc.archived_at is null) as customer_name
            from membership m
                     join app_user u on u.id = m.user_id
                     join role r on r.id = m.role_id
                     left join personnel pe on pe.company_id = m.company_id and pe.user_id = m.user_id
            where m.company_id = app_company_id()
            """;

    private CompanyUserView get(UUID userId) {
        return db.sql(SELECT + " and m.user_id = ?").param(userId).query(this::map).optional()
                .orElseThrow(ApiException::notFound);
    }

    /** Себе не змінюють (щоб не втратити доступ); представники замовника — як усі (крок В). */
    private CompanyUserView editable(UUID userId) {
        CompanyUserView user = get(userId);
        if (userId.equals(TenantContext.current().map(TenantContext.Tenant::userId).orElse(null))) {
            throw ApiException.conflict("cannot_change_self");
        }
        return user;
    }

    /**
     * Основна роль — того ж виду: представнику замовника — роль замовника, іншим — роль компанії (дозволи ролей
     * замовника інші, а представник прив'язаний до замовника).
     */
    private void requireSameKind(String role, boolean portal) {
        boolean ok = accounts.companyRole(role).map(r -> AccountService.PORTAL_ROLES.contains(r.baseCode()) == portal)
                .orElse(false);
        if (!ok) {
            throw ApiException.validation("role", "invalid_option");
        }
    }

    private static void withLastAdminCheck(java.util.function.Supplier<Integer> action) {
        try {
            action.get();
        } catch (DataIntegrityViolationException e) {
            if (String.valueOf(e.getMessage()).contains("at least one active admin")) {
                throw ApiException.conflict("last_admin");
            }
            throw e;
        }
    }

    private CompanyUserView map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        String role = rs.getString("role");
        String base = rs.getString("base_code");
        boolean portal = AccountService.PORTAL_ROLES.contains(base);
        String position = rs.getString("position");
        return new CompanyUserView(rs.getObject("id", UUID.class), rs.getString("full_name"), rs.getString("phone"), role,
                rs.getString("status"), portal, portal ? "portal" : "worker".equals(base) ? "worker" : "office",
                List.of((String[]) rs.getArray("extra_roles").getArray()), rs.getBoolean("all_projects"), rs.getLong("projects"),
                position == null ? null : json.readValue(position, new tools.jackson.core.type.TypeReference<Map<String, String>>() {
                }), rs.getString("customer_name"), rs.getObject("created_at", java.time.OffsetDateTime.class),
                "disabled".equals(rs.getString("status")) ? "disabled" : rs.getString("phone") == null ? "no_phone"
                        : rs.getBoolean("has_password") ? "ok" : "no_password",
                rs.getObject("personnel_id", UUID.class), rs.getObject("position_id", UUID.class), rs.getString("employment_type"),
                rs.getString("organization"), rs.getString("notes"));
    }
}
