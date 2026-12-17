package com.safetics.roles;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneOffset;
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
 * Крок А переробки доступу: додаткові ролі (права — об'єднання), «Усі проєкти» — позначка людини, дрібніші
 * дозволи складу (дія на центральному складі — лише з «усіма складами»).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MemberAccessTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "member-access-password";

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    TestApi admin;
    UUID worker;
    String project;
    String diesel;

    @BeforeAll
    void setUp() {
        UUID company = addCompany("Access Co");
        String hash = passwordEncoder.encode(PASSWORD);
        addMember(company, "+380679999901", hash, "admin");
        worker = addMember(company, "+380679999902", hash, "worker");
        admin = TestApi.loggedIn(port, "+380679999901", PASSWORD);
        admin.post("/api/v1/asset-types/install-template", Map.of("templateKey", "exploration-drilling"));
        diesel = admin.get("/api/v1/consumable-items").list().stream().<Map<?, ?>>map(i -> (Map<?, ?>) i)
                .filter(i -> "diesel".equals(i.get("code"))).findFirst().orElseThrow().get("id").toString();
        Map<String, Object> body = new HashMap<>();
        body.put("code", "AC-1");
        body.put("name", "Access project");
        body.put("customerId", admin.post("/api/v1/customers", Map.of("name", "Access Customer")).str("id"));
        body.put("timeZone", "UTC");
        body.put("startDate", LocalDate.now(ZoneOffset.UTC).minusDays(5).toString());
        body.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", 720)));
        project = admin.post("/api/v1/projects", body).str("id");
    }

    @Test
    void extraRolesAndAllProjects() {
        TestApi before = TestApi.loggedIn(port, "+380679999902", PASSWORD);
        assertThat(permissions(before)).doesNotContain("project.manage");
        assertThat(codes(before)).doesNotContain("AC-1");

        // Додаткова роль «Менеджер» і «Усі проєкти»
        assertThat(admin.put(access(), Map.of("extraRoles", List.of("no_such_role"), "allProjects", false)).field("extraRoles"))
                .isEqualTo("invalid_option");
        Response saved = admin.put(access(), Map.of("extraRoles", List.of("manager"), "allProjects", true));
        assertThat(saved.status()).as(saved.toString()).isEqualTo(200);
        assertThat(saved.str("role")).isEqualTo("worker");
        assertThat(saved.str("extraRoles")).contains("manager");
        assertThat(saved.at("allProjects")).isEqualTo(true);

        TestApi after = TestApi.loggedIn(port, "+380679999902", PASSWORD);
        assertThat(permissions(after)).as("права обох ролей").contains("project.manage", "task.view", "warehouse.receipt");
        assertThat(codes(after)).contains("AC-1");

        // Адмін видає й роль замовника (дозволів порталу в нього самого немає)
        Response client = admin.put(access(), Map.of("extraRoles", List.of("manager", "client_manager"), "allProjects", true));
        assertThat(client.status()).as(client.toString()).isEqualTo(200);
        assertThat(client.str("extraRoles")).contains("client_manager");

        // Прибрати — права й проєкти зникають
        admin.put(access(), Map.of("extraRoles", List.of(), "allProjects", false));
        TestApi again = TestApi.loggedIn(port, "+380679999902", PASSWORD);
        assertThat(permissions(again)).doesNotContain("project.manage");
        assertThat(codes(again)).doesNotContain("AC-1");
    }

    @Test
    void warehouseActionsAndCentral() {
        Map<String, Object> role = new HashMap<>();
        role.put("name", "Кладовщик");
        role.put("baseCode", "worker");
        role.put("permissions", List.of("task.view", "warehouse.project", "warehouse.receipt"));
        Response keeper = admin.post("/api/v1/roles", role);
        assertThat(keeper.status()).as(keeper.toString()).isEqualTo(201);
        UUID user = addMember(admin().sql("select company_id from project where id = ?").param(UUID.fromString(project))
                .query(UUID.class).single(), "+380679999903", passwordEncoder.encode(PASSWORD), "worker");
        admin.put("/api/v1/members/" + user + "/access", Map.of("extraRoles", List.of(keeper.str("code")), "allProjects", true));
        TestApi storekeeper = TestApi.loggedIn(port, "+380679999903", PASSWORD);

        String site = admin.post("/api/v1/warehouses", Map.of("name", "Склад AC", "projectId", project)).str("id");
        String central = admin.get("/api/v1/warehouses").list().stream().<Map<?, ?>>map(w -> (Map<?, ?>) w)
                .filter(w -> Boolean.TRUE.equals(w.get("central"))).findFirst().orElseThrow().get("id").toString();
        String today = LocalDate.now(ZoneOffset.UTC).toString();
        assertThat(storekeeper.post("/api/v1/stock/receipts", Map.of("warehouseId", site, "date", today,
                "lines", List.of(Map.of("itemId", diesel, "quantity", 10)))).status()).isEqualTo(201);
        assertThat(storekeeper.post("/api/v1/stock/receipts", Map.of("warehouseId", central, "date", today,
                "lines", List.of(Map.of("itemId", diesel, "quantity", 10)))).str("error")).isEqualTo("central_warehouse");
        assertThat(storekeeper.post("/api/v1/stock/inventory", Map.of("warehouseId", site, "date", today, "itemId", diesel,
                "actualQuantity", 5, "reason", "x")).status()).as("без інвентаризації").isEqualTo(403);
        assertThat(storekeeper.post("/api/v1/warehouses", Map.of("name", "X", "projectId", project)).status())
                .as("налаштування — ні").isEqualTo(403);
    }

    private String access() {
        return "/api/v1/members/" + worker + "/access";
    }

    private static List<String> permissions(TestApi api) {
        return ((List<?>) api.get("/api/v1/auth/me").at("permissions")).stream().map(String::valueOf).toList();
    }

    private static List<Object> codes(TestApi api) {
        return api.get("/api/v1/projects").list().stream().map(p -> (Object) ((Map<?, ?>) p).get("code")).toList();
    }
}
