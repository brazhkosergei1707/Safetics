package com.safetics.roles;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.safetics.core.export.ImportDtos.ImportResult;
import com.safetics.core.export.ImportDtos.ImportRow;
import com.safetics.core.export.TableExport;
import com.safetics.core.export.TableImport;
import com.safetics.core.web.ApiException;
import com.safetics.roles.RoleDtos.PermissionView;
import com.safetics.roles.RoleDtos.RoleRequest;
import com.safetics.roles.RoleDtos.RoleView;

/**
 * Ролі через Excel — матриця: рядок — роль (назва, основа), колонка — дозвіл («так» або порожньо). Наявна роль
 * (за назвою) — оновлюються дозволи; нова назва — нова роль на вказаній основі. Ті самі перевірки, що й на
 * екрані «Ролі»: «Адмін» не змінюється, дозвіл — лише для свого виду ролі, не більше прав, ніж має той, хто
 * змінює. Кожен рядок — у власній точці збереження; dryRun — усе відкочується, лишається звіт.
 */
@Service
public class RoleImportService {

    private static final List<String> YES = List.of("так", "yes", "true", "1", "да", "sim", "+", "x", "х", "✓");
    private static final List<String> NO = List.of("ні", "no", "false", "0", "нет", "não", "nao", "-");
    private static final Pattern CODE = Pattern.compile("\\(([a-z_]+\\.[a-z_]+)\\)\\s*$");

    /** Назви стандартних ролей (як у вебі, roles.*). */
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

    private final RoleService roles;
    private final TransactionTemplate outer;
    private final TransactionTemplate nested;

    public RoleImportService(RoleService roles, PlatformTransactionManager transactions) {
        this.roles = roles;
        this.outer = new TransactionTemplate(transactions);
        this.nested = new TransactionTemplate(transactions);
        this.nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    public TableExport.File template(String lang) {
        boolean uk = !"en".equals(lang);
        List<PermissionView> permissions = roles.permissions();
        List<String> header = new ArrayList<>(List.of(uk ? "Назва" : "Name", uk ? "Основа" : "Base"));
        permissions.forEach(p -> header.add(permissionHeader(p, uk)));
        List<List<Object>> rows = new ArrayList<>();
        for (RoleView role : roles.list()) {
            List<Object> row = new ArrayList<>();
            row.add(label(role, uk));
            row.add(baseLabel(role.baseCode(), uk));
            for (PermissionView p : permissions) {
                row.add(role.permissions().contains(p.code()) ? (uk ? "так" : "yes") : "");
            }
            rows.add(row);
        }
        List<TableExport.Validation> lists = new ArrayList<>();
        lists.add(new TableExport.Validation(1, ROLE_LABELS.keySet().stream().filter(c -> !"admin".equals(c))
                .map(c -> baseLabel(c, uk)).toList()));
        for (int i = 0; i < permissions.size(); i++) {
            lists.add(new TableExport.Validation(i + 2, List.of(uk ? "так" : "yes")));
        }
        return new TableExport.File("safetics-roles.xlsx", TableExport.XLSX,
                TableExport.xlsx(new TableExport.Table(header, rows), uk ? "Ролі" : "Roles", lists));
    }

    public ImportResult importRoles(TableImport.Sheet sheet, String lang, boolean dryRun) {
        int nameColumn = sheet.column("Назва", "Name");
        int baseColumn = sheet.column("Основа", "Base");
        if (nameColumn < 0) {
            throw ApiException.validation("file", "missing_columns");
        }
        // Колонки дозволів: «опис (код)» або просто код; інші колонки — ігноруються
        Map<Integer, String> permissionColumns = new LinkedHashMap<>();
        for (int i = 0; i < sheet.header().size(); i++) {
            String code = permissionCode(sheet.header().get(i));
            if (code != null) {
                permissionColumns.put(i, code);
            }
        }
        return outer.execute(status -> {
            List<RoleView> existing = roles.list();
            Map<String, RoleView> byName = new HashMap<>();
            for (RoleView role : existing) {
                byName.putIfAbsent(label(role, true).toLowerCase(Locale.ROOT), role);
                byName.putIfAbsent(label(role, false).toLowerCase(Locale.ROOT), role);
                byName.putIfAbsent(role.code().toLowerCase(Locale.ROOT), role);
            }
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
                String name = TableImport.Sheet.cell(row, nameColumn).trim();
                String baseText = baseColumn < 0 ? "" : TableImport.Sheet.cell(row, baseColumn).trim();
                Map<String, Boolean> wanted = new LinkedHashMap<>();
                permissionColumns.forEach((column, code) -> {
                    String text = TableImport.Sheet.cell(row, column).trim().toLowerCase(Locale.ROOT);
                    Boolean value = text.isEmpty() || NO.contains(text) ? Boolean.FALSE : YES.contains(text) ? Boolean.TRUE : null;
                    if (value == null) {
                        errors.put(code, "invalid_option");
                        detail[0] = text;
                    } else {
                        wanted.put(code, value);
                    }
                });
                if (name.isEmpty()) {
                    errors.put("name", "required");
                }
                RoleView role = name.isEmpty() ? null : byName.get(name.toLowerCase(Locale.ROOT));
                String base = null;
                if (role == null && !name.isEmpty()) {
                    base = baseCode(baseText);
                    if (baseText.isEmpty()) {
                        errors.put("baseCode", "required");
                    } else if (base == null || "admin".equals(base)) {
                        errors.put("baseCode", "invalid_option");
                        detail[0] = baseText;
                    }
                }
                if (errors.isEmpty()) {
                    try {
                        String newBase = base;
                        String action = nested.execute(s -> role == null ? create(name, newBase, wanted) : update(role, wanted));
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
                            e.fields().forEach((field, code) -> errors.put(field.startsWith("permissions") ? "permissions" : field, code));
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

    private String create(String name, String base, Map<String, Boolean> wanted) {
        List<String> permissions = wanted.entrySet().stream().filter(Map.Entry::getValue).map(Map.Entry::getKey).toList();
        roles.create(new RoleRequest(name, base, permissions));
        return "create";
    }

    /** Колонки, яких немає у файлі, лишаються як були. */
    private String update(RoleView role, Map<String, Boolean> wanted) {
        Set<String> permissions = new LinkedHashSet<>(role.permissions());
        wanted.forEach((code, on) -> {
            if (on) {
                permissions.add(code);
            } else {
                permissions.remove(code);
            }
        });
        if (permissions.equals(new LinkedHashSet<>(role.permissions()))) {
            return "unchanged";
        }
        if (!role.editable()) {
            throw ApiException.conflict("role_not_editable");
        }
        roles.update(role.id(), new RoleRequest(role.custom() ? role.name() : null, null, List.copyOf(permissions)));
        return "update";
    }

    // ---------------------------------------------------------------- допоміжне

    private static String label(RoleView role, boolean uk) {
        String[] labels = role.custom() ? null : ROLE_LABELS.get(role.code());
        return labels == null ? role.name() : labels[uk ? 0 : 1];
    }

    private static String baseLabel(String code, boolean uk) {
        String[] labels = ROLE_LABELS.get(code);
        return labels == null ? code : labels[uk ? 0 : 1];
    }

    private static String baseCode(String text) {
        for (Map.Entry<String, String[]> e : ROLE_LABELS.entrySet()) {
            if (e.getKey().equalsIgnoreCase(text) || e.getValue()[0].equalsIgnoreCase(text) || e.getValue()[1].equalsIgnoreCase(text)) {
                return e.getKey();
            }
        }
        return null;
    }

    private static String permissionHeader(PermissionView permission, boolean uk) {
        return uk ? permission.description() + " (" + permission.code() + ")" : permission.code();
    }

    /** «Опис (staff.manage)» або «staff.manage» → код дозволу з переліку; інше — null. */
    private static String permissionCode(String header) {
        String text = header == null ? "" : header.trim();
        Matcher matcher = CODE.matcher(text);
        String code = matcher.find() ? matcher.group(1) : text;
        return PermissionCatalog.contains(code) ? code : null;
    }
}
