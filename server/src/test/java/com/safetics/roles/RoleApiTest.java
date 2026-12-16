package com.safetics.roles;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.safetics.AbstractIntegrationTest;
import com.safetics.TestApi;
import com.safetics.TestApi.Response;

/**
 * Ролі компанії: копії стандартних ролей у кожній компанії, зміна дозволів адміном (інші компанії не
 * зачеплені), власні ролі «на основі», вид ролі (портал — лише дозволи порталу), «Адмін» не змінюється,
 * роль з людьми не видалити.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RoleApiTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "role-test-password";

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    TestApi admin;
    TestApi otherManager;

    @BeforeAll
    void setUp() {
        String hash = passwordEncoder.encode(PASSWORD);
        UUID company = addCompany("Roles Co");
        UUID other = addCompany("Roles Other Co");
        addMember(company, "+380679950001", hash, "admin");
        addMember(company, "+380679950002", hash, "manager");
        addMember(other, "+380679950003", hash, "manager");
        admin = TestApi.loggedIn(port, "+380679950001", PASSWORD);
        otherManager = TestApi.loggedIn(port, "+380679950003", PASSWORD);
    }

    @Test
    void companyHasOwnCopiesOfStandardRoles() {
        List<Map<?, ?>> roles = roles();
        assertThat(roles.stream().map(r -> (Object) r.get("code")).toList())
                .containsSubsequence("admin", "director", "head_manager", "manager", "worker", "client_rep", "client_manager");
        Map<?, ?> adminRole = role(roles, "admin");
        assertThat(adminRole.get("editable")).isEqualTo(false);
        assertThat(adminRole.get("custom")).isEqualTo(false);
        assertThat((List<?>) role(roles, "manager").get("members")).hasSize(1);
        assertThat(admin.get("/api/v1/permissions").list().stream().<Map<?, ?>>map(p -> (Map<?, ?>) p)
                .filter(p -> "client.create".equals(p.get("code"))).findFirst().orElseThrow().get("scope")).isEqualTo("staff");
        assertThat(admin.put("/api/v1/roles/" + adminRole.get("id"), Map.of("permissions", List.of())).str("error"))
                .isEqualTo("role_not_editable");
        // Назви ролей бачать усі учасники
        TestApi manager = TestApi.loggedIn(port, "+380679950002", PASSWORD);
        assertThat(manager.get("/api/v1/role-names").list()).hasSizeGreaterThanOrEqualTo(7);
        assertThat(manager.get("/api/v1/roles").status()).isEqualTo(403);
    }

    @Test
    void adminGivesManagerCustomerCreation() {
        TestApi before = TestApi.loggedIn(port, "+380679950002", PASSWORD);
        assertThat(before.post("/api/v1/customers", Map.of("name", "Before Co")).status()).isEqualTo(403);

        Map<?, ?> managerRole = role(roles(), "manager");
        List<Object> permissions = new ArrayList<>((List<?>) managerRole.get("permissions"));
        // Лише «Створення замовників», без «Усі замовники компанії» (як у 10.6)
        permissions.add("client.create");
        Response updated = admin.put("/api/v1/roles/" + managerRole.get("id"), Map.of("permissions", permissions));
        assertThat(updated.status()).isEqualTo(200);
        assertThat(List.<Object>copyOf((List<?>) updated.at("permissions"))).contains("client.create");

        // Нові дозволи — з новим токеном; новий замовник ще не на проєкті — автор його бачить
        TestApi after = TestApi.loggedIn(port, "+380679950002", PASSWORD);
        Response created = after.post("/api/v1/customers", Map.of("name", "After Co"));
        assertThat(created.status()).as(created.toString()).isEqualTo(201);
        assertThat(after.get("/api/v1/customers/" + created.str("id")).str("name")).isEqualTo("After Co");
        assertThat(after.get("/api/v1/customers").list().toString()).contains("After Co");
        // Менеджер іншої компанії — без змін
        assertThat(otherManager.post("/api/v1/customers", Map.of("name", "Other Co")).status()).isEqualTo(403);
    }

    @Test
    void customRoleBasedOnManager() {
        Map<?, ?> managerRole = role(roles(), "manager");
        Map<String, Object> body = new HashMap<>();
        body.put("name", "Старший менеджер");
        body.put("baseCode", "manager");
        body.put("permissions", List.of("project.manage", "project.assign", "task.view", "client.view"));
        Response created = admin.post("/api/v1/roles", body);
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.str("code")).startsWith("custom_");
        assertThat(created.at("custom")).isEqualTo(true);
        assertThat(managerRole.get("id")).isNotEqualTo(created.str("id"));
        assertThat(admin.post("/api/v1/roles", body).field("name")).isEqualTo("duplicate");

        // Користувач з власною роллю; відповідальний менеджер — роль на основі «Менеджера»
        Response user = admin.post("/api/v1/users", Map.of("phone", "+380679950010", "fullName", "Senior Manager",
                "role", created.str("code"), "password", PASSWORD));
        assertThat(user.status()).isEqualTo(201);
        assertThat(user.str("role")).isEqualTo(created.str("code"));
        Map<String, Object> project = new HashMap<>();
        project.put("code", "RL-1");
        project.put("name", "Roles project");
        project.put("timeZone", "UTC");
        project.put("startDate", LocalDate.now(ZoneOffset.UTC).toString());
        project.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", 720)));
        project.put("managerId", user.str("userId"));
        Response saved = admin.post("/api/v1/projects", project);
        assertThat(saved.status()).isEqualTo(201);
        assertThat(saved.str("managerId")).isEqualTo(user.str("userId"));

        TestApi senior = TestApi.loggedIn(port, "+380679950010", PASSWORD);
        assertThat(senior.get("/api/v1/projects/" + saved.str("id")).status()).isEqualTo(200);

        // Роль з людьми не видалити; без людей — можна
        assertThat(admin.delete("/api/v1/roles/" + created.str("id")).str("error")).isEqualTo("role_in_use");
        Map<String, Object> empty = new HashMap<>(body);
        empty.put("name", "Тимчасова");
        Response temporary = admin.post("/api/v1/roles", empty);
        assertThat(admin.delete("/api/v1/roles/" + temporary.str("id")).status()).isEqualTo(204);
        assertThat(admin.delete("/api/v1/roles/" + managerRole.get("id")).str("error")).isEqualTo("role_not_custom");
    }

    @Test
    void portalRoleGetsOnlyPortalPermissions() {
        Map<String, Object> body = new HashMap<>();
        body.put("name", "Геолог-наглядач");
        body.put("baseCode", "client_rep");
        body.put("permissions", List.of("report.view", "task.view"));
        assertThat(admin.post("/api/v1/roles", body).field("permissions[1]")).isEqualTo("not_for_role_kind");
        body.put("permissions", List.of("report.view", "report.review"));
        assertThat(admin.post("/api/v1/roles", body).status()).isEqualTo(201);
        body.put("baseCode", "admin");
        body.put("name", "Другий адмін");
        assertThat(admin.post("/api/v1/roles", body).field("baseCode")).isEqualTo("invalid_option");
    }

    private List<Map<?, ?>> roles() {
        return admin.get("/api/v1/roles").list().stream().<Map<?, ?>>map(r -> (Map<?, ?>) r).toList();
    }

    private static Map<?, ?> role(List<Map<?, ?>> roles, String code) {
        return roles.stream().filter(r -> code.equals(r.get("code"))).findFirst().orElseThrow();
    }
}
