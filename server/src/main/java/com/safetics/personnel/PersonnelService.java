package com.safetics.personnel;

import static com.safetics.customers.CustomerService.blankToNull;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.safetics.core.audit.AuditService;
import com.safetics.core.auth.AccountService;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;
import com.safetics.personnel.PersonnelDtos.PersonnelLoginRequest;
import com.safetics.personnel.PersonnelDtos.PersonnelLoginResponse;
import com.safetics.personnel.PersonnelDtos.PersonnelRequest;
import com.safetics.personnel.PersonnelDtos.PersonnelView;
import com.safetics.personnel.PersonnelDtos.PositionView;

/**
 * Профіль людини компанії (крок Г1: виконавець = користувач): посада, тип зайнятості, організація; на нього
 * посилаються бригади, табель, призначення. Кожен профіль має користувача; телефон і пароль необов'язкові —
 * без них людина не входить. Ролі — за правилом «не більше прав, ніж маєш сам»; ролі порталу тут не видаються.
 */
@Service
public class PersonnelService {

    static final Set<String> EMPLOYMENT_TYPES = Set.of("staff", "subcontractor", "hired");

    private static final String WORKER_ROLE = "worker";

    private static final String SELECT = """
            select p.id, p.full_name, p.phone, p.employment_type, p.organization, p.position_id, p.user_id,
                   case when m.status = 'active' and u.phone is not null and u.password_hash is not null then r.code end as login_role,
                   p.notes, p.version, p.archived_at
            from personnel p
                     left join membership m on m.company_id = p.company_id and m.user_id = p.user_id
                     left join role r on r.id = m.role_id
                     left join app_user u on u.id = p.user_id
            """;

    public record Filter(String query, UUID positionId, boolean includeArchived) {
    }

    private final JdbcClient db;
    private final PositionService positions;
    private final AccountService accounts;
    private final AuditService audit;
    private final org.springframework.security.crypto.password.PasswordEncoder passwords;

    public PersonnelService(JdbcClient db, PositionService positions, AccountService accounts, AuditService audit,
                            org.springframework.security.crypto.password.PasswordEncoder passwords) {
        this.db = db;
        this.positions = positions;
        this.accounts = accounts;
        this.audit = audit;
        this.passwords = passwords;
    }

    // ---------------------------------------------------------------- людина = користувач

    /** Профіль людини: посада, тип зайнятості, організація, примітки. */
    public record Profile(UUID positionId, String employmentType, String organization, String notes) {
    }

    /** Телефон для входу: «+» і цифри; порожній або закороткий — без телефону (null). */
    public static String normalizePhone(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String digits = raw.replaceAll("[^0-9]", "");
        if (digits.length() < 7) {
            throw ApiException.validation("phone", "invalid_format");
        }
        return "+" + digits;
    }

    /**
     * Нова людина компанії (кроку Г1: «виконавця без входу» немає). Телефон необов'язковий; є такий обліковий запис —
     * той самий (членство в цій компанії, якщо його немає); пароль необов'язковий — без нього людина не входить.
     * Профіль — завжди. Повертає id користувача.
     */
    @Transactional
    public UUID createPerson(String fullName, String rawPhone, String password, String roleCode, Profile profile,
                             UUID customerId) {
        UUID companyId = TenantContext.requireCompanyId();
        String phone = normalizePhone(rawPhone);
        AccountService.RoleRef role = accounts.companyRole(roleCode).orElseThrow(() -> ApiException.validation("role", "invalid_option"));
        // Крок В: представник замовника — звичайна людина; замовник обов'язковий (контактна особа замовника)
        boolean portal = AccountService.PORTAL_ROLES.contains(role.baseCode());
        if (portal) {
            if (customerId == null) {
                throw ApiException.validation("customerId", "required");
            }
            Boolean known = db.sql("select exists (select 1 from customer where id = ? and company_id = ? and archived_at is null)")
                    .params(customerId, companyId).query(Boolean.class).single();
            if (!Boolean.TRUE.equals(known)) {
                throw ApiException.validation("customerId", "not_found");
            }
        }
        accounts.requireNotMoreThanOwn(roleCode);
        if (password != null && !password.isEmpty() && password.length() < 8) {
            throw ApiException.validation("password", "too_short");
        }
        checkPosition(profile.positionId(), null);
        String employmentType = employmentType(profile.employmentType());
        UUID userId = phone == null ? null
                : db.sql("select id from app_user where phone = ?").param(phone).query(UUID.class).optional().orElse(null);
        if (userId == null) {
            userId = db.sql("insert into app_user (phone, full_name, password_hash) values (?, ?, ?) returning id")
                    .params(phone, fullName.trim(), password == null || password.isEmpty() ? null : passwords.encode(password))
                    .query(UUID.class).single();
        }
        String status = db.sql("select status from membership where company_id = ? and user_id = ?").params(companyId, userId)
                .query(String.class).optional().orElse(null);
        if (status == null) {
            db.sql("insert into membership (company_id, user_id, role_id) values (?, ?, ?)").params(companyId, userId, role.id()).update();
        } else if ("disabled".equals(status)) {
            db.sql("update membership set role_id = ?, status = 'active' where company_id = ? and user_id = ?")
                    .params(role.id(), companyId, userId).update();
        } else {
            throw ApiException.conflict("already_member");
        }
        if (portal) {
            db.sql("""
                            insert into customer_contact (company_id, customer_id, full_name, phone, user_id)
                            values (?, ?, ?, ?, ?)
                            """).params(companyId, customerId, fullName.trim(), phone, userId).update();
            // Доступ до поточних активних проєктів замовника — разово (далі список керується вручну)
            db.sql("""
                            insert into project_access (company_id, project_id, user_id, granted_by)
                            select p.company_id, p.id, ?, ?
                            from project p
                            where p.customer_id = ? and p.status = 'active'
                            on conflict do nothing
                            """).params(userId, currentUserId(), customerId).update();
            audit.record("user", userId, "add_person", Map.of("role", roleCode, "customerId", customerId));
            return userId;
        }
        UUID existing = db.sql("select id from personnel where company_id = ? and user_id = ?").params(companyId, userId)
                .query(UUID.class).optional().orElse(null);
        if (existing == null) {
            db.sql("""
                            insert into personnel (company_id, full_name, phone, employment_type, organization, position_id, notes, user_id)
                            values (?, ?, ?, ?, ?, ?, ?, ?)
                            """)
                    .params(companyId, fullName.trim(), phone, employmentType, blankToNull(profile.organization()), profile.positionId(),
                            blankToNull(profile.notes()), userId)
                    .update();
        } else {
            saveProfile(userId, fullName, profile);
        }
        audit.record("user", userId, "add_person", Map.of("role", roleCode, "phone", phone == null ? "" : phone));
        return userId;
    }

    /** Профіль користувача: оновити; немає (адмін, доданий до Г1) — створити. */
    @Transactional
    public void saveProfile(UUID userId, String fullName, Profile profile) {
        UUID companyId = TenantContext.requireCompanyId();
        String employmentType = employmentType(profile.employmentType());
        UUID existing = db.sql("select id from personnel where company_id = ? and user_id = ?").params(companyId, userId)
                .query(UUID.class).optional().orElse(null);
        if (existing == null) {
            checkPosition(profile.positionId(), null);
            String phone = db.sql("select phone from app_user where id = ?").param(userId).query(String.class).optional().orElse(null);
            db.sql("""
                            insert into personnel (company_id, full_name, phone, employment_type, organization, position_id, notes, user_id)
                            values (?, ?, ?, ?, ?, ?, ?, ?)
                            """)
                    .params(companyId, fullName.trim(), phone, employmentType, blankToNull(profile.organization()), profile.positionId(),
                            blankToNull(profile.notes()), userId)
                    .update();
            return;
        }
        checkPosition(profile.positionId(), get(existing).positionId());
        db.sql("""
                        update personnel set full_name = ?, employment_type = ?, organization = ?, position_id = ?, notes = ?,
                                             version = version + 1, updated_at = now()
                        where id = ?
                        """)
                .params(fullName.trim(), employmentType, blankToNull(profile.organization()), profile.positionId(),
                        blankToNull(profile.notes()), existing)
                .update();
    }

    /**
     * Відкрити вхід: телефон (якщо його ще немає; зайнятий іншим — phone_taken) і пароль (якщо його ще немає;
     * інакше password_set — пароль змінює сама людина).
     */
    @Transactional
    public void setLogin(UUID userId, String rawPhone, String password) {
        record Account(String phone, String hash) {
        }
        Account account = db.sql("select phone, password_hash from app_user where id = ?").param(userId)
                .query((rs, n) -> new Account(rs.getString("phone"), rs.getString("password_hash"))).optional()
                .orElseThrow(ApiException::notFound);
        String phone = normalizePhone(rawPhone);
        if (phone != null && !phone.equals(account.phone())) {
            if (account.phone() != null) {
                throw ApiException.validation("phone", "immutable");
            }
            if (Boolean.TRUE.equals(db.sql("select exists (select 1 from app_user where phone = ?)").param(phone).query(Boolean.class).single())) {
                throw ApiException.validation("phone", "phone_taken");
            }
            db.sql("update app_user set phone = ? where id = ?").params(phone, userId).update();
            db.sql("update personnel set phone = ?, updated_at = now() where user_id = ?").params(phone, userId).update();
            db.sql("update customer_contact set phone = ?, updated_at = now() where user_id = ?").params(phone, userId).update();
        }
        if (password != null && !password.isEmpty()) {
            if (password.length() < 8) {
                throw ApiException.validation("password", "too_short");
            }
            if (account.hash() != null) {
                // Пароль уже є — змінює його сама людина (обліковий запис може бути й в інших компаніях)
                throw ApiException.conflict("password_set");
            }
            db.sql("update app_user set password_hash = ? where id = ?").params(passwords.encode(password), userId).update();
            db.sql("update refresh_token set revoked_at = now() where user_id = ? and revoked_at is null").param(userId).update();
        }
        audit.record("user", userId, "set_login", Map.of("phone", phone != null, "password", password != null && !password.isEmpty()));
    }

    /** Виконавець зі старого API → користувач: телефон є в платформі — той самий запис, інакше новий без пароля. */
    private void linkUser(UUID personnelId, String rawPhone, String fullName) {
        UUID companyId = TenantContext.requireCompanyId();
        String phone;
        try {
            phone = normalizePhone(rawPhone);
        } catch (ApiException e) {
            phone = null;
        }
        UUID userId = phone == null ? null
                : db.sql("select id from app_user where phone = ?").param(phone).query(UUID.class).optional().orElse(null);
        if (userId != null && Boolean.TRUE.equals(db.sql(
                        "select exists (select 1 from personnel where company_id = ? and user_id = ? and id <> ?)")
                .params(companyId, userId, personnelId).query(Boolean.class).single())) {
            throw ApiException.validation("phone", "duplicate_person");
        }
        if (userId == null) {
            userId = db.sql("insert into app_user (phone, full_name) values (?, ?) returning id").params(phone, fullName.trim())
                    .query(UUID.class).single();
        }
        if (!Boolean.TRUE.equals(db.sql("select exists (select 1 from membership where company_id = ? and user_id = ?)")
                .params(companyId, userId).query(Boolean.class).single())) {
            UUID role = accounts.companyRole(WORKER_ROLE).orElseThrow().id();
            db.sql("insert into membership (company_id, user_id, role_id) values (?, ?, ?)").params(companyId, userId, role).update();
        }
        db.sql("update personnel set user_id = ? where id = ?").params(userId, personnelId).update();
    }

    // ---------------------------------------------------------------- читання

    public List<PersonnelView> list(Filter filter) {
        StringBuilder where = new StringBuilder(" where 1 = 1");
        List<Object> params = new ArrayList<>();
        if (!filter.includeArchived()) {
            where.append(" and p.archived_at is null");
        }
        if (filter.positionId() != null) {
            where.append(" and p.position_id = ?");
            params.add(filter.positionId());
        }
        if (filter.query() != null && !filter.query().isBlank()) {
            String like = "%" + filter.query().trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            where.append(" and (p.full_name ilike ? or p.phone ilike ? or p.organization ilike ?)");
            params.add(like);
            params.add(like);
            params.add(like);
        }
        return db.sql(SELECT + where + " order by lower(p.full_name)").params(params).query(PersonnelService::map).list();
    }

    public PersonnelView get(UUID id) {
        return find(id).orElseThrow(ApiException::notFound);
    }

    public Optional<PersonnelView> find(UUID id) {
        return db.sql(SELECT + " where p.id = ?").param(id).query(PersonnelService::map).optional();
    }

    // ---------------------------------------------------------------- зміни

    @Transactional
    public PersonnelView create(PersonnelRequest request) {
        String employmentType = employmentType(request.employmentType());
        checkPosition(request.positionId(), null);
        UUID id = db.sql("""
                        insert into personnel (company_id, full_name, phone, employment_type, organization, position_id, notes)
                        values (?, ?, ?, ?, ?, ?, ?)
                        returning id
                        """)
                .params(TenantContext.requireCompanyId(), request.fullName().trim(), blankToNull(request.phone()),
                        employmentType, blankToNull(request.organization()), request.positionId(),
                        blankToNull(request.notes()))
                .query(UUID.class).single();
        linkUser(id, request.phone(), request.fullName());
        audit.record("personnel", id, "create", Map.of("fullName", request.fullName().trim(), "employmentType", employmentType));
        return get(id);
    }

    @Transactional
    public PersonnelView update(UUID id, PersonnelRequest request) {
        PersonnelView existing = get(id);
        if (request.version() == null) {
            throw ApiException.validation("version", "required");
        }
        if (request.version() != existing.version()) {
            throw ApiException.conflict("stale_version");
        }
        String employmentType = employmentType(request.employmentType());
        checkPosition(request.positionId(), existing.positionId());
        int updated = db.sql("""
                        update personnel
                        set full_name = ?, phone = ?, employment_type = ?, organization = ?, position_id = ?, notes = ?,
                            version = version + 1, updated_at = now()
                        where id = ? and version = ?
                        """)
                // Телефон — це телефон входу: змінюється лише з «немає» на «є» (setLogin)
                .params(request.fullName().trim(), existing.userId() == null ? blankToNull(request.phone()) : existing.phone(),
                        employmentType,
                        blankToNull(request.organization()), request.positionId(), blankToNull(request.notes()),
                        id, request.version())
                .update();
        if (updated == 0) {
            throw ApiException.conflict("stale_version");
        }
        if (existing.userId() != null) {
            db.sql("update app_user set full_name = ? where id = ?").params(request.fullName().trim(), existing.userId()).update();
            if (existing.phone() == null && request.phone() != null && !request.phone().isBlank()) {
                setLogin(existing.userId(), request.phone(), null);
            }
        }
        PersonnelView saved = get(id);
        Map<String, Object> changes = new LinkedHashMap<>();
        compare(changes, "fullName", existing.fullName(), saved.fullName());
        compare(changes, "phone", existing.phone(), saved.phone());
        compare(changes, "employmentType", existing.employmentType(), saved.employmentType());
        compare(changes, "organization", existing.organization(), saved.organization());
        compare(changes, "positionId", existing.positionId(), saved.positionId());
        compare(changes, "notes", existing.notes(), saved.notes());
        if (!changes.isEmpty()) {
            audit.record("personnel", id, "update", changes);
        }
        return saved;
    }

    /** В архів — лише без поточних і майбутніх призначень; вхід у систему закривається. */
    @Transactional
    public PersonnelView archive(UUID id) {
        PersonnelView existing = get(id);
        if (existing.archived()) {
            return existing;
        }
        Long active = db.sql("""
                        select count(*) from personnel_assignment
                        where personnel_id = ? and (end_date is null or end_date >= current_date)
                        """)
                .param(id).query(Long.class).single();
        if (active > 0) {
            throw ApiException.conflict("has_active_assignment");
        }
        if (existing.userId() != null) {
            revokeLogin(id);
        }
        db.sql("update personnel set archived_at = now(), version = version + 1, updated_at = now() where id = ?")
                .param(id).update();
        audit.record("personnel", id, "archive", null);
        return get(id);
    }

    public PersonnelView restore(UUID id) {
        PersonnelView existing = get(id);
        if (!existing.archived()) {
            return existing;
        }
        db.sql("update personnel set archived_at = null, version = version + 1, updated_at = now() where id = ?")
                .param(id).update();
        audit.record("personnel", id, "restore", null);
        return get(id);
    }

    // ---------------------------------------------------------------- вхід у систему

    @Transactional
    public PersonnelLoginResponse grantLogin(UUID id, PersonnelLoginRequest request) {
        PersonnelView person = get(id);
        if (person.archived()) {
            throw ApiException.conflict("personnel_archived");
        }
        // Вхід виконавця — роль «Виконавець» або власна роль компанії на її основі; офісні ролі дає адмін
        String role = request.role() == null || request.role().isBlank() ? WORKER_ROLE : request.role();
        boolean workerRole = accounts.companyRole(role).map(r -> WORKER_ROLE.equals(r.baseCode())).orElse(false);
        if (!workerRole) {
            throw ApiException.validation("role", "invalid_option");
        }
        accounts.requireNotMoreThanOwn(role);
        if (person.phone() == null) {
            throw ApiException.validation("phone", "required");
        }
        if (person.userId() != null) {
            // Людина вже користувач (крок Г1): увімкнути вхід — членство активне, пароль, якщо його ще немає
            db.sql("update membership set status = 'active' where company_id = ? and user_id = ? and status <> 'active'")
                    .params(TenantContext.requireCompanyId(), person.userId()).update();
            boolean noPassword = db.sql("select password_hash is null from app_user where id = ?").param(person.userId())
                    .query(Boolean.class).single();
            if (noPassword) {
                if (request.password() == null || request.password().isEmpty()) {
                    throw ApiException.validation("password", "required");
                }
                setLogin(person.userId(), person.phone(), request.password());
            }
            db.sql("""
                            insert into project_access (company_id, project_id, user_id, granted_by)
                            select a.company_id, a.project_id, ?, ?
                            from personnel_assignment a
                            where a.personnel_id = ? and (a.end_date is null or a.end_date >= current_date)
                            on conflict do nothing
                            """)
                    .params(person.userId(), currentUserId(), id).update();
            return new PersonnelLoginResponse(get(id), noPassword);
        }
        AccountService.Granted granted = accounts.grant(person.phone(), person.fullName(), request.password(),
                role, true);
        Optional<String> actualRole = accounts.activeRoleOf(granted.userId());
        if (accounts.activeBaseRoleOf(granted.userId()).map(AccountService.PORTAL_ROLES::contains).orElse(false)) {
            throw ApiException.conflict("already_member");
        }
        db.sql("update personnel set user_id = ?, version = version + 1, updated_at = now() where id = ?")
                .params(granted.userId(), id).update();
        // Доступ до проєктів, на які людину вже призначено (поточні й майбутні призначення)
        db.sql("""
                        insert into project_access (company_id, project_id, user_id, granted_by)
                        select a.company_id, a.project_id, ?, ?
                        from personnel_assignment a
                        where a.personnel_id = ? and (a.end_date is null or a.end_date >= current_date)
                        on conflict do nothing
                        """)
                .params(granted.userId(), currentUserId(), id).update();
        audit.record("personnel", id, "grant_login",
                Map.of("role", actualRole.orElse(role), "userId", granted.userId(), "newAccount", granted.newAccount()));
        return new PersonnelLoginResponse(get(id), granted.newAccount());
    }

    @Transactional
    public PersonnelView revokeLogin(UUID id) {
        PersonnelView person = get(id);
        if (person.userId() == null) {
            return person;
        }
        if (person.userId().equals(currentUserId())) {
            throw ApiException.conflict("cannot_revoke_self");
        }
        String activeRole = db.sql("""
                        select r.code from membership m join role r on r.id = m.role_id
                        where m.company_id = ? and m.user_id = ? and m.status = 'active'
                        """).params(TenantContext.requireCompanyId(), person.userId()).query(String.class).optional().orElse(null);
        if (activeRole != null) {
            accounts.requireNotMoreThanOwn(activeRole);
            try {
                accounts.disable(person.userId());
            } catch (DataIntegrityViolationException e) {
                if (String.valueOf(e.getMessage()).contains("at least one active admin")) {
                    throw ApiException.conflict("last_admin");
                }
                throw e;
            }
        }
        db.sql("update personnel set version = version + 1, updated_at = now() where id = ?").param(id).update();
        audit.record("personnel", id, "revoke_login", Map.of("userId", person.userId()));
        return get(id);
    }

    // ---------------------------------------------------------------- правила

    private void checkPosition(UUID positionId, UUID currentPositionId) {
        if (positionId == null || positionId.equals(currentPositionId)) {
            return;
        }
        PositionView position = positions.find(positionId)
                .orElseThrow(() -> ApiException.validation("positionId", "not_found"));
        if (position.archived()) {
            throw ApiException.validation("positionId", "archived");
        }
    }

    static String employmentType(String raw) {
        String value = raw == null || raw.isBlank() ? "staff" : raw;
        if (!EMPLOYMENT_TYPES.contains(value)) {
            throw ApiException.validation("employmentType", "invalid_option");
        }
        return value;
    }

    private static UUID currentUserId() {
        return TenantContext.current().map(TenantContext.Tenant::userId).orElse(null);
    }

    private static void compare(Map<String, Object> changes, String key, Object before, Object after) {
        if (!Objects.equals(before, after)) {
            changes.put(key, Arrays.asList(before, after));
        }
    }

    private static PersonnelView map(ResultSet rs, int rowNum) throws SQLException {
        return new PersonnelView(
                rs.getObject("id", UUID.class),
                rs.getString("full_name"),
                rs.getString("phone"),
                rs.getString("employment_type"),
                rs.getString("organization"),
                rs.getObject("position_id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getString("login_role"),
                rs.getString("notes"),
                rs.getInt("version"),
                rs.getObject("archived_at") != null);
    }
}
