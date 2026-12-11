package com.safetics.roles;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.safetics.core.audit.AuditService;
import com.safetics.core.auth.AccountService;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;
import com.safetics.roles.RoleDtos.PermissionView;
import com.safetics.roles.RoleDtos.RoleMember;
import com.safetics.roles.RoleDtos.RoleNameView;
import com.safetics.roles.RoleDtos.RoleRequest;
import com.safetics.roles.RoleDtos.RoleView;

/**
 * Ролі компанії (2026-12-11). У кожної компанії — власні копії стандартних ролей; адмін змінює їхні
 * дозволи й створює власні ролі «на основі» стандартної (вид ролі — офіс / виконавець / портал —
 * береться з основи). «Адмін» не змінюється (усі дозволи — компанія не втратить доступ); власну роль
 * на основі «Адміна» не створити. Нові дозволи діють після оновлення токена (до 15 хв) або входу.
 *
 * <p>Перевірки: дозвіл — з {@link PermissionCatalog} і підходить виду ролі (портал — лише дозволи
 * порталу); «не більше, ніж маєш сам» — для доданих дозволів ({@link AccountService#canGrant}).
 */
@Service
public class RoleService {

    /** Стандартні ролі в порядку показу; власні — після них за назвою. */
    private static final List<String> STANDARD = List.of("admin", "director", "head_manager", "manager", "worker",
            "client_rep", "client_manager");

    private final JdbcClient db;
    private final AuditService audit;

    public RoleService(JdbcClient db, AuditService audit) {
        this.db = db;
        this.audit = audit;
    }

    private record Row(UUID id, String code, String name, String baseCode, boolean custom) {
    }

    // ---------------------------------------------------------------- читання

    public List<PermissionView> permissions() {
        Map<String, String> descriptions = new HashMap<>();
        db.sql("select code, description from permission")
                .query((rs, n) -> descriptions.put(rs.getString("code"), rs.getString("description"))).list();
        return PermissionCatalog.entries().stream()
                .filter(e -> descriptions.containsKey(e.code()))
                .map(e -> new PermissionView(e.code(), e.group(), e.scope().name().toLowerCase(), descriptions.get(e.code())))
                .toList();
    }

    public List<RoleView> list() {
        List<Row> rows = rows();
        Map<UUID, List<String>> permissions = new HashMap<>();
        db.sql("""
                        select rp.role_id, rp.permission_code
                        from role_permission rp join role r on r.id = rp.role_id
                        where r.company_id = ?
                        order by rp.permission_code
                        """)
                .param(TenantContext.requireCompanyId())
                .query((rs, n) -> {
                    String code = rs.getString("permission_code");
                    if (PermissionCatalog.contains(code)) {
                        permissions.computeIfAbsent(rs.getObject("role_id", UUID.class), k -> new ArrayList<>()).add(code);
                    }
                    return null;
                })
                .list();
        Map<UUID, List<RoleMember>> members = new HashMap<>();
        db.sql("""
                        select m.role_id, u.id, u.full_name, m.status
                        from membership m join app_user u on u.id = m.user_id
                        where m.company_id = ?
                        order by m.status, u.full_name
                        """)
                .param(TenantContext.requireCompanyId())
                .query((rs, n) -> members.computeIfAbsent(rs.getObject("role_id", UUID.class), k -> new ArrayList<>())
                        .add(new RoleMember(rs.getObject("id", UUID.class), rs.getString("full_name"), rs.getString("status"))))
                .list();
        return rows.stream()
                .map(r -> new RoleView(r.id(), r.code(), r.name(), r.baseCode(), r.custom(), !"admin".equals(r.baseCode()),
                        permissions.getOrDefault(r.id(), List.of()), members.getOrDefault(r.id(), List.of())))
                .toList();
    }

    public List<RoleNameView> names() {
        return rows().stream().map(r -> new RoleNameView(r.code(), r.name(), r.baseCode(), r.custom())).toList();
    }

    public RoleView get(UUID id) {
        return list().stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow(ApiException::notFound);
    }

    // ---------------------------------------------------------------- зміни

    @Transactional
    public RoleView create(RoleRequest request) {
        String base = request.baseCode();
        if (base == null || !STANDARD.contains(base) || "admin".equals(base)) {
            throw ApiException.validation("baseCode", base == null ? "required" : "invalid_option");
        }
        String name = requireName(request.name(), null);
        Set<String> wanted = validPermissions(base, request.permissions());
        requireGrantable(wanted);

        UUID companyId = TenantContext.requireCompanyId();
        String code = "custom_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        UUID id = db.sql("""
                        insert into role (company_id, code, name, is_system, base_code)
                        values (?, ?, ?, false, ?)
                        returning id
                        """)
                .params(companyId, code, name, base).query(UUID.class).single();
        // Дозволи поза переліком (старі зі специфікації) — як у ролі-основи
        db.sql("""
                        insert into role_permission (role_id, permission_code, company_id)
                        select ?, rp.permission_code, ?
                        from role b join role_permission rp on rp.role_id = b.id
                        where b.company_id = ? and b.code = ?
                        """)
                .params(id, companyId, companyId, base).update();
        deletePermissions(id, PermissionCatalog.entries().stream().map(PermissionCatalog.Entry::code).toList());
        insertPermissions(id, companyId, wanted);
        audit.record("role", id, "create", Map.of("name", name, "baseCode", base, "permissions", List.copyOf(wanted)));
        return get(id);
    }

    @Transactional
    public RoleView update(UUID id, RoleRequest request) {
        Row role = row(id);
        if ("admin".equals(role.baseCode())) {
            throw ApiException.conflict("role_not_editable");
        }
        Map<String, Object> changes = new LinkedHashMap<>();
        if (role.custom()) {
            String name = requireName(request.name(), id);
            if (!name.equals(role.name())) {
                db.sql("update role set name = ? where id = ?").params(name, id).update();
                changes.put("name", Map.of("from", role.name(), "to", name));
            }
        }
        Set<String> wanted = validPermissions(role.baseCode(), request.permissions());
        Set<String> current = new LinkedHashSet<>(get(id).permissions());
        Set<String> added = new LinkedHashSet<>(wanted);
        added.removeAll(current);
        Set<String> removed = new LinkedHashSet<>(current);
        removed.removeAll(wanted);
        requireGrantable(added);
        if (!removed.isEmpty()) {
            deletePermissions(id, removed);
            changes.put("removed", List.copyOf(removed));
        }
        if (!added.isEmpty()) {
            insertPermissions(id, TenantContext.requireCompanyId(), added);
            changes.put("added", List.copyOf(added));
        }
        if (!changes.isEmpty()) {
            audit.record("role", id, "update", changes);
        }
        return get(id);
    }

    @Transactional
    public void delete(UUID id) {
        Row role = row(id);
        if (!role.custom()) {
            throw ApiException.conflict("role_not_custom");
        }
        int members = db.sql("select count(*) from membership where role_id = ?").param(id).query(Integer.class).single();
        if (members > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "role_in_use", Map.of("count", String.valueOf(members)));
        }
        db.sql("delete from role where id = ?").param(id).update();
        audit.record("role", id, "delete", Map.of("name", role.name()));
    }

    // ---------------------------------------------------------------- допоміжне

    private List<Row> rows() {
        List<Row> rows = new ArrayList<>(db.sql("""
                        select id, code, name, base_code, code <> base_code as custom
                        from role
                        where company_id = ?
                        """)
                .param(TenantContext.requireCompanyId())
                .query((rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                        rs.getString("base_code"), rs.getBoolean("custom")))
                .list());
        rows.sort((a, b) -> {
            int ia = a.custom() ? STANDARD.size() : STANDARD.indexOf(a.code());
            int ib = b.custom() ? STANDARD.size() : STANDARD.indexOf(b.code());
            return ia != ib ? Integer.compare(ia, ib) : a.name().compareToIgnoreCase(b.name());
        });
        return rows;
    }

    private Row row(UUID id) {
        return rows().stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow(ApiException::notFound);
    }

    private String requireName(String raw, UUID self) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty()) {
            throw ApiException.validation("name", "required");
        }
        if (name.length() > 100) {
            throw ApiException.validation("name", "too_long");
        }
        boolean taken = rows().stream()
                .anyMatch(r -> !r.id().equals(self) && r.custom() && r.name().equalsIgnoreCase(name));
        if (taken) {
            throw ApiException.validation("name", "duplicate");
        }
        return name;
    }

    private static Set<String> validPermissions(String baseCode, List<String> requested) {
        Set<String> result = new LinkedHashSet<>();
        Map<String, String> errors = new LinkedHashMap<>();
        for (int i = 0; i < requested.size(); i++) {
            String code = requested.get(i);
            var entry = PermissionCatalog.find(code);
            if (entry.isEmpty()) {
                errors.put("permissions[" + i + "]", "invalid_option");
            } else if (!entry.get().allowedFor(baseCode)) {
                errors.put("permissions[" + i + "]", "not_for_role_kind");
            } else {
                result.add(code);
            }
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        return result;
    }

    private static void requireGrantable(Set<String> permissions) {
        if (!AccountService.canGrant(permissions)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "role_exceeds_own", Map.of());
        }
    }

    private void deletePermissions(UUID roleId, java.util.Collection<String> codes) {
        for (String code : codes) {
            db.sql("delete from role_permission where role_id = ? and permission_code = ?").params(roleId, code).update();
        }
    }

    private void insertPermissions(UUID roleId, UUID companyId, Set<String> permissions) {
        for (String code : permissions) {
            db.sql("""
                            insert into role_permission (role_id, permission_code, company_id) values (?, ?, ?)
                            on conflict do nothing
                            """)
                    .params(roleId, code, companyId).update();
        }
    }
}
