package com.safetics.core.auth;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.safetics.core.auth.MemberController.MemberAccessRequest;
import com.safetics.core.auth.MemberController.MemberAccessView;
import com.safetics.core.auth.UserController.AddUserRequest;
import com.safetics.core.auth.UserController.ChangeRoleRequest;
import com.safetics.core.auth.UserController.CompanyUserView;
import com.safetics.core.auth.UserController.UserLoginRequest;
import com.safetics.core.auth.UserController.UserProjectRequest;
import com.safetics.core.auth.UserController.UserProjectView;
import com.safetics.core.auth.UserController.UserUpdateRequest;
import com.safetics.core.export.ImportDtos.ImportResult;
import com.safetics.core.export.ImportDtos.ImportRow;
import com.safetics.core.export.TableExport;
import com.safetics.core.export.TableImport;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Користувачі через Excel: шаблон — усі люди компанії, крім представників замовника (профіль, вхід, ролі,
 * «Усі проєкти», проєкти, статус), з випадаючими списками. Імпорт: порожній ID — нова людина, інакше зміни
 * наявної. Кожен рядок — тими самими діями, що й у картці людини (ті самі перевірки прав: не ширше за власні,
 * себе не змінюють, телефон — лише якщо його ще немає, пароль — лише якщо його ще немає), у власній точці
 * збереження: рядок з помилкою не заважає іншим. dryRun — усе відкочується, лишається звіт.
 */
@Service
public class UserImportService {

    private static final List<String> YES = List.of("так", "yes", "true", "1", "да", "sim", "+", "x", "х");
    private static final List<String> NO = List.of("ні", "no", "false", "0", "нет", "não", "nao", "-");

    /** Назви стандартних ролей (як у вебі, roles.*): у файлі — назва, не код. */
    private static final Map<String, String[]> ROLE_LABELS = new LinkedHashMap<>();

    static {
        ROLE_LABELS.put("admin", new String[] {"Адмін", "Admin"});
        ROLE_LABELS.put("director", new String[] {"Керівник", "Director"});
        ROLE_LABELS.put("head_manager", new String[] {"Головний менеджер", "Head manager"});
        ROLE_LABELS.put("manager", new String[] {"Менеджер", "Manager"});
        ROLE_LABELS.put("worker", new String[] {"Виконавець", "Worker"});
        ROLE_LABELS.put("client_rep", new String[] {"Представник замовника", "Customer representative"});
        ROLE_LABELS.put("client_manager", new String[] {"Менеджер замовника", "Customer manager"});
    }

    private static final Map<String, String[]> EMPLOYMENT_LABELS = Map.of(
            "staff", new String[] {"Штатний", "Staff"},
            "subcontractor", new String[] {"Субпідрядник", "Subcontractor"},
            "hired", new String[] {"Найманий", "Hired"});

    private static final List<String> KEYS = List.of("id", "fullName", "phone", "password", "role", "extraRoles", "position",
            "employmentType", "organization", "notes", "status", "allProjects", "projects");

    private final JdbcClient db;
    private final UserController users;
    private final MemberController members;
    private final JsonMapper json;
    private final TransactionTemplate outer;
    private final TransactionTemplate nested;

    public UserImportService(JdbcClient db, UserController users, MemberController members, JsonMapper json,
                             PlatformTransactionManager transactions) {
        this.db = db;
        this.users = users;
        this.members = members;
        this.json = json;
        this.outer = new TransactionTemplate(transactions);
        this.nested = new TransactionTemplate(transactions);
        this.nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    /** Ролі (код ↔ назва), посади (id ↔ назва), проєкти (код ↔ id) компанії. */
    private record Context(boolean uk, Map<String, String> roleLabel, Map<String, String> roleByName,
                           Map<UUID, String> positionLabel, Map<String, UUID> positionByName, Map<String, UUID> projects) {
    }

    // ---------------------------------------------------------------- шаблон

    public TableExport.File template(String lang) {
        Context ctx = context(lang);
        List<String> header = KEYS.stream().map(k -> header(k, ctx.uk())).toList();
        List<List<Object>> rows = new ArrayList<>();
        for (CompanyUserView user : users.list()) {
            if (user.portal()) {
                continue;
            }
            List<String> projectCodes = db.sql("""
                            select p.code from project_access pa join project p on p.id = pa.project_id
                            where pa.company_id = app_company_id() and pa.user_id = ? order by p.code
                            """)
                    .param(user.userId()).query(String.class).list();
            List<Object> row = new ArrayList<>();
            row.add(user.userId().toString());
            row.add(user.fullName());
            row.add(nvl(user.phone()));
            row.add("");
            row.add(ctx.roleLabel().getOrDefault(user.role(), user.role()));
            row.add(String.join(", ", user.extraRoles().stream().map(r -> ctx.roleLabel().getOrDefault(r, r)).toList()));
            row.add(user.positionId() == null ? "" : ctx.positionLabel().getOrDefault(user.positionId(), ""));
            row.add(user.employmentType() == null ? "" : employmentLabel(user.employmentType(), ctx.uk()));
            row.add(nvl(user.organization()));
            row.add(nvl(user.notes()));
            row.add(statusLabel(!"disabled".equals(user.status()), ctx.uk()));
            // Позначка людини «Усі проєкти» (не права ролей — їх файл не змінює)
            row.add(yesNo(members.access(user.userId()).allProjects(), ctx.uk()));
            row.add(String.join(", ", projectCodes));
            rows.add(row);
        }
        List<TableExport.Validation> lists = new ArrayList<>();
        lists.add(new TableExport.Validation(KEYS.indexOf("role"), staffRoles(ctx)));
        lists.add(new TableExport.Validation(KEYS.indexOf("position"), List.copyOf(ctx.positionLabel().values())));
        lists.add(new TableExport.Validation(KEYS.indexOf("employmentType"),
                List.of("staff", "subcontractor", "hired").stream().map(e -> employmentLabel(e, ctx.uk())).toList()));
        lists.add(new TableExport.Validation(KEYS.indexOf("status"), List.of(statusLabel(true, ctx.uk()), statusLabel(false, ctx.uk()))));
        lists.add(new TableExport.Validation(KEYS.indexOf("allProjects"), List.of(yesNo(true, ctx.uk()), yesNo(false, ctx.uk()))));
        return new TableExport.File("safetics-users.xlsx", TableExport.XLSX,
                TableExport.xlsx(new TableExport.Table(header, rows), ctx.uk() ? "Користувачі" : "Users", lists));
    }

    // ---------------------------------------------------------------- імпорт

    /** Що просить рядок файлу (null — колонки немає у файлі: не змінюється). */
    private record Wanted(String fullName, String phone, String password, String role, List<String> extraRoles,
                          UUID positionId, String employmentType, String organization, String notes, Boolean active,
                          Boolean allProjects, Set<UUID> projects) {
    }

    public ImportResult importUsers(TableImport.Sheet sheet, String lang, boolean dryRun) {
        Context ctx = context(lang);
        Map<String, Integer> index = new HashMap<>();
        for (String key : KEYS) {
            index.put(key, sheet.column(header(key, true), header(key, false), key));
        }
        // Усі колонки шаблону, крім ID і пароля: порожня клітинка — «немає значення», а не «не змінювати»
        if (KEYS.stream().filter(k -> !k.equals("id") && !k.equals("password")).anyMatch(k -> index.get(k) < 0)) {
            throw ApiException.validation("file", "missing_columns");
        }
        return outer.execute(status -> {
            List<ImportRow> rows = new ArrayList<>();
            int created = 0;
            int updated = 0;
            int unchanged = 0;
            int failed = 0;
            for (int i = 0; i < sheet.rows().size(); i++) {
                List<String> row = sheet.rows().get(i);
                if (row.stream().allMatch(c -> c == null || c.isBlank())) {
                    continue;
                }
                int rowNumber = i + 2;
                Map<String, String> errors = new LinkedHashMap<>();
                String[] detail = {null};
                String name = cell(row, index, "fullName");
                Wanted wanted = parse(row, index, ctx, errors, detail);
                String idText = cell(row, index, "id");
                UUID id = null;
                if (!idText.isEmpty()) {
                    try {
                        id = UUID.fromString(idText);
                    } catch (IllegalArgumentException e) {
                        errors.put("id", "invalid_format");
                    }
                }
                if (errors.isEmpty()) {
                    UUID target = id;
                    try {
                        String action = nested.execute(s -> target == null ? create(wanted) : update(target, wanted));
                        switch (Objects.requireNonNull(action)) {
                            case "create" -> created++;
                            case "update" -> updated++;
                            default -> unchanged++;
                        }
                        rows.add(new ImportRow(rowNumber, name, action, Map.of(), null));
                        continue;
                    } catch (ApiException e) {
                        if (e.fields().isEmpty()) {
                            errors.put("row", e.code());
                        } else {
                            e.fields().forEach((field, code) -> errors.put(columnKey(field), code));
                        }
                    }
                }
                failed++;
                rows.add(new ImportRow(rowNumber, name, "error", errors, detail[0]));
            }
            if (dryRun) {
                status.setRollbackOnly();
            }
            return new ImportResult(rows, created, updated, unchanged, failed, !dryRun);
        });
    }

    private Wanted parse(List<String> row, Map<String, Integer> index, Context ctx, Map<String, String> errors, String[] detail) {
        String fullName = cell(row, index, "fullName");
        if (fullName.isEmpty()) {
            errors.put("fullName", "required");
        }
        String role = null;
        if (present(index, "role")) {
            String text = cell(row, index, "role");
            role = text.isEmpty() ? null : ctx.roleByName().get(text.toLowerCase(Locale.ROOT));
            if (text.isEmpty()) {
                errors.put("role", "required");
            } else if (role == null) {
                errors.put("role", "invalid_option");
                detail[0] = text;
            }
        }
        List<String> extra = null;
        if (present(index, "extraRoles")) {
            extra = new ArrayList<>();
            for (String text : split(cell(row, index, "extraRoles"))) {
                String code = ctx.roleByName().get(text.toLowerCase(Locale.ROOT));
                if (code == null) {
                    errors.put("extraRoles", "invalid_option");
                    detail[0] = text;
                } else {
                    extra.add(code);
                }
            }
        }
        UUID position = null;
        String positionText = cell(row, index, "position");
        if (!positionText.isEmpty()) {
            position = ctx.positionByName().get(positionText.toLowerCase(Locale.ROOT));
            if (position == null) {
                errors.put("position", "invalid_option");
                detail[0] = positionText;
            }
        }
        String employment = null;
        String employmentText = cell(row, index, "employmentType");
        if (!employmentText.isEmpty()) {
            employment = employmentCode(employmentText);
            if (employment == null) {
                errors.put("employmentType", "invalid_option");
                detail[0] = employmentText;
            }
        }
        Boolean active = null;
        if (present(index, "status")) {
            String text = cell(row, index, "status").toLowerCase(Locale.ROOT);
            active = text.isEmpty() || text.equals("активний") || text.equals("active") ? Boolean.TRUE
                    : text.equals("вимкнений") || text.equals("disabled") ? Boolean.FALSE : null;
            if (active == null) {
                errors.put("status", "invalid_option");
                detail[0] = text;
            }
        }
        Boolean all = null;
        if (present(index, "allProjects")) {
            String text = cell(row, index, "allProjects").toLowerCase(Locale.ROOT);
            all = text.isEmpty() || NO.contains(text) ? Boolean.FALSE : YES.contains(text) ? Boolean.TRUE : null;
            if (all == null) {
                errors.put("allProjects", "invalid_option");
                detail[0] = text;
            }
        }
        Set<UUID> projects = null;
        if (present(index, "projects")) {
            projects = new LinkedHashSet<>();
            for (String code : split(cell(row, index, "projects"))) {
                UUID project = ctx.projects().get(code.toLowerCase(Locale.ROOT));
                if (project == null) {
                    errors.put("projects", "not_found");
                    detail[0] = code;
                } else {
                    projects.add(project);
                }
            }
        }
        return new Wanted(fullName, blankToNull(cell(row, index, "phone")), blankToNull(cell(row, index, "password")), role, extra,
                position, employment, blankToNull(cell(row, index, "organization")), blankToNull(cell(row, index, "notes")), active,
                all, projects);
    }

    private String create(Wanted wanted) {
        if (wanted.role() == null) {
            throw ApiException.validation("role", "required");
        }
        requireStaff(wanted.role());
        CompanyUserView user = users.add(new AddUserRequest(wanted.phone(), wanted.fullName(), wanted.role(), wanted.password(),
                wanted.positionId(), wanted.employmentType(), wanted.organization(), wanted.notes(), null));
        UUID id = user.userId();
        boolean all = Boolean.TRUE.equals(wanted.allProjects());
        List<String> extra = wanted.extraRoles() == null ? List.of() : wanted.extraRoles();
        if (!extra.isEmpty() || all) {
            members.saveAccess(id, new MemberAccessRequest(extra, all));
        }
        if (wanted.projects() != null) {
            for (UUID project : wanted.projects()) {
                users.addProject(id, new UserProjectRequest(project));
            }
        }
        if (Boolean.FALSE.equals(wanted.active())) {
            users.disable(id);
        }
        return "create";
    }

    private String update(UUID id, Wanted wanted) {
        CompanyUserView user;
        try {
            user = users.one(id);
        } catch (ApiException e) {
            throw ApiException.validation("id", "not_found");
        }
        if (user.portal()) {
            throw ApiException.validation("id", "not_found");
        }
        boolean changed = false;
        // Ім'я й профіль
        if (!wanted.fullName().equals(user.fullName()) || !Objects.equals(wanted.positionId(), user.positionId())
                || !Objects.equals(employmentOrDefault(wanted.employmentType()), employmentOrDefault(user.employmentType()))
                || !Objects.equals(wanted.organization(), blankToNull(user.organization()))
                || !Objects.equals(wanted.notes(), blankToNull(user.notes()))) {
            users.update(id, new UserUpdateRequest(wanted.fullName(), wanted.positionId(), wanted.employmentType(),
                    wanted.organization(), wanted.notes()));
            changed = true;
        }
        // Увімкнути — до проєктів (доступ дають лише активним); вимкнути — наприкінці
        boolean disabled = "disabled".equals(user.status());
        if (Boolean.TRUE.equals(wanted.active()) && disabled) {
            users.enable(id);
            changed = true;
        }
        // Вхід: телефон — лише якщо його ще немає, пароль — лише якщо його ще немає
        String phone = wanted.phone() == null ? null : com.safetics.personnel.PersonnelService.normalizePhone(wanted.phone());
        boolean newPhone = phone != null && !phone.equals(user.phone());
        if (newPhone && user.phone() != null) {
            throw ApiException.validation("phone", "immutable");
        }
        if (newPhone || wanted.password() != null) {
            users.setLogin(id, new UserLoginRequest(newPhone ? phone : null, wanted.password()));
            changed = true;
        }
        if (wanted.role() != null && !wanted.role().equals(user.role())) {
            requireStaff(wanted.role());
            users.changeRole(id, new ChangeRoleRequest(wanted.role()));
            changed = true;
        }
        if (wanted.extraRoles() != null || wanted.allProjects() != null) {
            MemberAccessView access = members.access(id);
            List<String> extra = wanted.extraRoles() == null ? access.extraRoles()
                    : wanted.extraRoles().stream().filter(r -> !r.equals(access.role())).distinct().toList();
            boolean all = wanted.allProjects() == null ? access.allProjects() : wanted.allProjects();
            if (!new LinkedHashSet<>(extra).equals(new LinkedHashSet<>(access.extraRoles())) || all != access.allProjects()) {
                members.saveAccess(id, new MemberAccessRequest(extra, all));
                changed = true;
            }
        }
        if (wanted.projects() != null) {
            Set<UUID> current = new LinkedHashSet<>(users.projects(id).stream().map(UserProjectView::projectId).toList());
            for (UUID project : wanted.projects()) {
                if (!current.contains(project)) {
                    users.addProject(id, new UserProjectRequest(project));
                    changed = true;
                }
            }
            for (UUID project : current) {
                if (!wanted.projects().contains(project)) {
                    users.removeProject(id, project);
                    changed = true;
                }
            }
        }
        if (Boolean.FALSE.equals(wanted.active()) && !disabled) {
            users.disable(id);
            changed = true;
        }
        return changed ? "update" : "unchanged";
    }

    // ---------------------------------------------------------------- довідники

    private Context context(String lang) {
        boolean uk = !"en".equals(lang);
        Map<String, String> roleLabel = new LinkedHashMap<>();
        Map<String, String> roleByName = new HashMap<>();
        db.sql("select code, name, base_code, code <> base_code as custom from role where company_id = ? order by name")
                .param(TenantContext.requireCompanyId())
                .query((rs, n) -> {
                    String code = rs.getString("code");
                    String[] labels = rs.getBoolean("custom") ? null : ROLE_LABELS.get(code);
                    String label = labels == null ? rs.getString("name") : labels[uk ? 0 : 1];
                    roleLabel.put(code, label);
                    if (labels != null) {
                        roleByName.putIfAbsent(labels[0].toLowerCase(Locale.ROOT), code);
                        roleByName.putIfAbsent(labels[1].toLowerCase(Locale.ROOT), code);
                    }
                    roleByName.putIfAbsent(code.toLowerCase(Locale.ROOT), code);
                    return null;
                })
                .list();
        // Власні ролі — за назвою (назви стандартних мають перевагу лише для стандартних)
        roleLabel.forEach((code, label) -> roleByName.putIfAbsent(label.toLowerCase(Locale.ROOT), code));
        Map<UUID, String> positionLabel = new LinkedHashMap<>();
        Map<String, UUID> positionByName = new HashMap<>();
        db.sql("select id, name from position where company_id = app_company_id() order by archived_at nulls first")
                .query((rs, n) -> {
                    UUID id = rs.getObject("id", UUID.class);
                    Map<String, String> names = json.readValue(rs.getString("name"), new TypeReference<Map<String, String>>() {
                    });
                    String label = names.getOrDefault(uk ? "uk" : "en", names.values().stream().findFirst().orElse(""));
                    positionLabel.put(id, label);
                    names.values().forEach(v -> positionByName.putIfAbsent(v.toLowerCase(Locale.ROOT), id));
                    return null;
                })
                .list();
        Map<String, UUID> projects = new HashMap<>();
        db.sql("select code, id from project where company_id = app_company_id()")
                .query((rs, n) -> projects.put(rs.getString("code").toLowerCase(Locale.ROOT), rs.getObject("id", UUID.class)))
                .list();
        return new Context(uk, roleLabel, roleByName, positionLabel, positionByName, projects);
    }

    /** Ролі компанії для списку «Роль» (без ролей порталу замовника). */
    private List<String> staffRoles(Context ctx) {
        List<String> result = new ArrayList<>();
        db.sql("select code from role where company_id = ? and base_code not in ('client_rep', 'client_manager')")
                .param(TenantContext.requireCompanyId())
                .query(String.class).list()
                .forEach(code -> result.add(ctx.roleLabel().get(code)));
        result.sort(String.CASE_INSENSITIVE_ORDER);
        return result;
    }

    private void requireStaff(String role) {
        String base = db.sql("select base_code from role where company_id = ? and code = ?")
                .params(TenantContext.requireCompanyId(), role).query(String.class).optional().orElse(null);
        if (base == null || AccountService.PORTAL_ROLES.contains(base)) {
            throw ApiException.validation("role", "invalid_option");
        }
    }

    // ---------------------------------------------------------------- допоміжне

    private static String header(String key, boolean uk) {
        return switch (key) {
            case "id" -> "ID";
            case "fullName" -> uk ? "ПІБ" : "Full name";
            case "phone" -> uk ? "Телефон" : "Phone";
            case "password" -> uk ? "Пароль" : "Password";
            case "role" -> uk ? "Роль" : "Role";
            case "extraRoles" -> uk ? "Додаткові ролі" : "Extra roles";
            case "position" -> uk ? "Посада" : "Position";
            case "employmentType" -> uk ? "Зайнятість" : "Employment";
            case "organization" -> uk ? "Організація" : "Organization";
            case "notes" -> uk ? "Примітки" : "Notes";
            case "status" -> uk ? "Статус" : "Status";
            case "allProjects" -> uk ? "Усі проєкти" : "All projects";
            case "projects" -> uk ? "Проєкти" : "Projects";
            default -> key;
        };
    }

    /** Поле помилки дії → колонка файлу. */
    private static String columnKey(String field) {
        return switch (field) {
            case "positionId" -> "position";
            case "customerId", "userId" -> "role";
            case "projectId" -> "projects";
            default -> KEYS.contains(field) ? field : field.startsWith("extraRoles") ? "extraRoles" : field;
        };
    }

    private static boolean present(Map<String, Integer> index, String key) {
        return index.get(key) != null && index.get(key) >= 0;
    }

    private static String cell(List<String> row, Map<String, Integer> index, String key) {
        Integer column = index.get(key);
        return column == null || column < 0 ? "" : TableImport.Sheet.cell(row, column).trim();
    }

    private static List<String> split(String text) {
        List<String> result = new ArrayList<>();
        for (String part : text.split("[,;\\n]")) {
            if (!part.isBlank()) {
                result.add(part.trim());
            }
        }
        return result;
    }

    private static String employmentLabel(String code, boolean uk) {
        String[] labels = EMPLOYMENT_LABELS.get(code);
        return labels == null ? code : labels[uk ? 0 : 1];
    }

    private static String employmentCode(String text) {
        for (Map.Entry<String, String[]> e : EMPLOYMENT_LABELS.entrySet()) {
            if (e.getKey().equalsIgnoreCase(text) || e.getValue()[0].equalsIgnoreCase(text) || e.getValue()[1].equalsIgnoreCase(text)) {
                return e.getKey();
            }
        }
        return null;
    }

    private static String employmentOrDefault(String code) {
        return code == null || code.isBlank() ? "staff" : code;
    }

    private static String statusLabel(boolean active, boolean uk) {
        return active ? (uk ? "активний" : "active") : (uk ? "вимкнений" : "disabled");
    }

    private static String yesNo(boolean value, boolean uk) {
        return value ? (uk ? "так" : "yes") : (uk ? "ні" : "no");
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
