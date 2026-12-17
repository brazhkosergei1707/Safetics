package com.safetics.core.auth;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.safetics.core.audit.AuditService;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;

import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Учасники поточної компанії (обліковий запис + роль). Потрібні, щоб обрати, кому дати доступ до
 * проєкту. Повне керування людьми і ролями — пізніше (staff.manage).
 */
@RestController
@RequestMapping("/api/v1/members")
@Tag(name = "members")
public class MemberController {

    /**
     * portal — роль порталу замовника (бачить проєкти свого замовника без окремого доступу);
     * allProjects — «Усі проєкти» (позначка людини або project.access_all у будь-якій її ролі); canLogin — є телефон
     * і пароль.
     */
    public record MemberView(
            @NotNull UUID userId,
            @NotNull String fullName,
            String phone,
            @NotNull String role,
            @NotNull String baseRole,
            @NotNull String status,
            @NotNull boolean portal,
            @NotNull boolean allProjects,
            @NotNull boolean canLogin) {
    }

    /** Ролі людини: основна (як і раніше) + додаткові; права — об'єднання; allProjects — «Усі проєкти». */
    public record MemberAccessView(
            @NotNull UUID userId,
            @NotNull String role,
            @NotNull List<String> extraRoles,
            @NotNull boolean allProjects) {
    }

    public record MemberAccessRequest(
            @NotNull List<String> extraRoles,
            @NotNull Boolean allProjects) {
    }

    private final JdbcClient db;
    private final AccountService accounts;
    private final AuditService audit;

    public MemberController(JdbcClient db, AccountService accounts, AuditService audit) {
        this.db = db;
        this.accounts = accounts;
        this.audit = audit;
    }

    @GetMapping("/{userId}/access")
    @PreAuthorize("hasAnyAuthority('staff.manage', 'personnel.manage')")
    public MemberAccessView access(@PathVariable("userId") UUID userId) {
        String role = db.sql("""
                        select r.code from membership m join role r on r.id = m.role_id
                        where m.company_id = app_company_id() and m.user_id = ?
                        """)
                .param(userId).query(String.class).optional().orElseThrow(ApiException::notFound);
        List<String> extra = db.sql("""
                        select r.code from membership_role mr join role r on r.id = mr.role_id
                        where mr.company_id = app_company_id() and mr.user_id = ? order by r.code
                        """)
                .param(userId).query(String.class).list();
        boolean all = Boolean.TRUE.equals(db.sql("select all_projects from membership where company_id = app_company_id() and user_id = ?")
                .param(userId).query(Boolean.class).single());
        return new MemberAccessView(userId, role, extra, all);
    }

    /** Додаткові ролі й «Усі проєкти»: кожну роль — не більше прав, ніж має той, хто видає. */
    @PutMapping("/{userId}/access")
    @PreAuthorize("hasAnyAuthority('staff.manage', 'personnel.manage')")
    @Transactional
    public MemberAccessView saveAccess(@PathVariable("userId") UUID userId, @Valid @RequestBody MemberAccessRequest request) {
        MemberAccessView current = access(userId);
        UUID companyId = TenantContext.requireCompanyId();
        LinkedHashSet<String> codes = new LinkedHashSet<>(request.extraRoles());
        codes.remove(current.role());
        for (String code : codes) {
            if (accounts.companyRole(code).isEmpty()) {
                throw ApiException.validation("extraRoles", "invalid_option");
            }
            if (!current.extraRoles().contains(code)) {
                accounts.requireNotMoreThanOwn(code);
            }
        }
        db.sql("delete from membership_role where company_id = ? and user_id = ?").params(companyId, userId).update();
        for (String code : codes) {
            db.sql("""
                            insert into membership_role (company_id, user_id, role_id)
                            select ?, ?, id from role where company_id = ? and code = ?
                            """)
                    .params(companyId, userId, companyId, code).update();
        }
        db.sql("update membership set all_projects = ? where company_id = ? and user_id = ?")
                .params(request.allProjects(), companyId, userId).update();
        audit.record("user", userId, "access", Map.of("extraRoles", List.copyOf(codes), "allProjects", request.allProjects()));
        return access(userId);
    }

    @GetMapping
    @PreAuthorize("hasAuthority('project.manage') or hasAuthority('project.access') or hasAuthority('staff.manage')")
    public List<MemberView> list() {
        return db.sql("""
                        select u.id, u.full_name, u.phone, r.code as role, r.base_code, m.status,
                               member_all_projects(m.company_id, m.user_id) as all_projects,
                               user_can_login(m.user_id) as can_login
                        from membership m
                                 join app_user u on u.id = m.user_id
                                 join role r on r.id = m.role_id
                        where m.company_id = app_company_id()
                        order by u.full_name
                        """)
                .query((rs, n) -> new MemberView(
                        rs.getObject("id", UUID.class),
                        rs.getString("full_name"),
                        rs.getString("phone"),
                        rs.getString("role"),
                        rs.getString("base_code"),
                        rs.getString("status"),
                        AccountService.PORTAL_ROLES.contains(rs.getString("base_code")),
                        rs.getBoolean("all_projects"),
                        rs.getBoolean("can_login")))
                .list();
    }
}
