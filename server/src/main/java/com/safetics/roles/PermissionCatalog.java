package com.safetics.roles;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Дозволи, які адмін бачить і ставить у ролях («Користувачі» → «Ролі»). Лише ті, що справді
 * перевіряє код; старі дозволи зі специфікації в ролях лишаються, але не показуються й не змінюються.
 * Назви й підказки — у перекладах вебу (permissions.&lt;код&gt;).
 *
 * <p>Новий дозвіл у коді → міграція (permission + системні ролі й усі їх копії) → рядок тут.
 */
public final class PermissionCatalog {

    /** Кому можна видати: staff — працівникам (офіс і виконавці), portal — ролям порталу замовника, both — усім. */
    public enum Scope { STAFF, PORTAL, BOTH }

    public record Entry(String code, String group, Scope scope) {
        public boolean allowedFor(String baseCode) {
            boolean portal = com.safetics.core.auth.AccountService.PORTAL_ROLES.contains(baseCode);
            return scope == Scope.BOTH || (scope == Scope.PORTAL) == portal;
        }
    }

    private static final Map<String, Entry> ENTRIES = new LinkedHashMap<>();

    static {
        add("company", Scope.STAFF, "staff.manage", "audit.view", "catalog.manage");
        add("customers", Scope.STAFF, "client.view", "client.view_all", "client.create", "client.edit", "portal.manage");
        add("projects", Scope.STAFF, "project.create", "project.manage", "project.access_all", "project.access",
                "project.assign");
        add("people", Scope.STAFF, "personnel.manage");
        add("equipment", Scope.STAFF, "asset.view", "asset.view_all", "asset.edit");
        add("services", Scope.BOTH, "service.plan");
        add("services", Scope.STAFF, "plan.view", "plan.edit");
        add("work", Scope.STAFF, "task.view", "task.view_all");
        add("reports", Scope.BOTH, "report.view");
        add("reports", Scope.PORTAL, "report.review");
        add("items", Scope.STAFF, "item.view");
        add("items", Scope.PORTAL, "item.view_client");
        add("warehouse", Scope.STAFF, "warehouse.project", "warehouse.request", "warehouse.receipt", "warehouse.transfer",
                "warehouse.inventory", "warehouse.serial", "warehouse.view", "warehouse.manage");
        add("warehouse", Scope.PORTAL, "warehouse.view_client");
        add("monthly", Scope.STAFF, "monthly_report.manage");
        add("monthly", Scope.PORTAL, "monthly_report.approve");
    }

    private PermissionCatalog() {
    }

    private static void add(String group, Scope scope, String... codes) {
        for (String code : codes) {
            ENTRIES.put(code, new Entry(code, group, scope));
        }
    }

    public static List<Entry> entries() {
        return List.copyOf(ENTRIES.values());
    }

    public static Optional<Entry> find(String code) {
        return Optional.ofNullable(ENTRIES.get(code));
    }

    public static boolean contains(String code) {
        return ENTRIES.containsKey(code);
    }
}
