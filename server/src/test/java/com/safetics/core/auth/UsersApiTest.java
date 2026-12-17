package com.safetics.core.auth;

import static org.assertj.core.api.Assertions.assertThat;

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

/** Люди компанії (крок Г1: кожна людина — користувач): додати, вхід, роль, вимкнути — staff.manage або personnel.manage. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class UsersApiTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "users-test-password";

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    UUID adminId;
    UUID workerId;
    UUID portalId;
    TestApi admin;
    TestApi manager;
    TestApi helper;

    @BeforeAll
    void setUp() {
        UUID company = addCompany("Users Co");
        String hash = passwordEncoder.encode(PASSWORD);
        adminId = addMember(company, "+380679200001", hash, "admin");
        addMember(company, "+380679200002", hash, "manager");
        workerId = addMember(company, "+380679200003", hash, "worker");
        portalId = addMember(company, "+380679200004", hash, "client_rep");
        admin = TestApi.loggedIn(port, "+380679200001", PASSWORD);
        manager = TestApi.loggedIn(port, "+380679200002", PASSWORD);
        addMember(company, "+380679200005", hash, "worker");
        helper = TestApi.loggedIn(port, "+380679200005", PASSWORD);
    }

    @Test
    void addUserWithRole() {
        assertThat(admin.post("/api/v1/users", Map.of("phone", "+380679200010", "fullName", "Director",
                "role", "client_rep", "password", "director-pass")).field("customerId")).as("представнику — замовник").isEqualTo("required");
        assertThat(admin.post("/api/v1/users", Map.of("phone", "+380679200010", "fullName", "Director",
                "role", "director", "password", "short")).field("password")).isEqualTo("too_short");
        Response added = admin.post("/api/v1/users", Map.of("phone", "+380679200010", "fullName", "Director",
                "role", "director", "password", "director-pass"));
        assertThat(added.status()).isEqualTo(201);
        assertThat(added.str("role")).isEqualTo("director");
        assertThat(added.str("login")).isEqualTo("ok");
        assertThat(added.str("personnelId")).as("профіль людини — завжди").isNotNull();
        assertThat(TestApi.loggedIn(port, "+380679200010", "director-pass").get("/api/v1/auth/me").str("company.role"))
                .isEqualTo("director");
        assertThat(admin.post("/api/v1/users", Map.of("phone", "+380679200010", "fullName", "Again", "role", "manager"))
                .status()).isEqualTo(409);
        // Виконавець — така сама людина: роль «Виконавець», пароль необов'язковий
        Response worker = admin.post("/api/v1/users", Map.of("phone", "+380679200011", "fullName", "Worker", "role", "worker",
                "employmentType", "subcontractor", "organization", "Geo Drill"));
        assertThat(worker.status()).isEqualTo(201);
        assertThat(worker.str("login")).isEqualTo("no_password");
        assertThat(worker.str("employmentType")).isEqualTo("subcontractor");
        assertThat(worker.str("organization")).isEqualTo("Geo Drill");
        Response head = admin.post("/api/v1/users", Map.of("phone", "+380679200012", "fullName", "Head",
                "role", "head_manager", "password", "head-pass"));
        assertThat(head.str("role")).isEqualTo("head_manager");
    }

    @Test
    void customerRepresentativeAddedInUsers() {
        // Крок В: представник замовника — звичайна людина; доступ лише до проєктів зі списку
        String customer = admin.post("/api/v1/customers", Map.of("name", "Users Customer")).str("id");
        java.util.Map<String, Object> body = new java.util.HashMap<>();
        body.put("code", "USR-C1");
        body.put("name", "Customer project");
        body.put("customerId", customer);
        body.put("timeZone", "UTC");
        body.put("startDate", java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString());
        body.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", 720)));
        String active = admin.post("/api/v1/projects", body).str("id");

        Response rep = admin.post("/api/v1/users", Map.of("fullName", "Rep In Users", "phone", "+380679200030",
                "role", "client_rep", "password", "rep-password", "customerId", customer));
        assertThat(rep.status()).as(rep.toString()).isEqualTo(201);
        assertThat(rep.str("kind")).isEqualTo("portal");
        assertThat(rep.str("customerName")).isEqualTo("Users Customer");
        TestApi portal = TestApi.loggedIn(port, "+380679200030", "rep-password");
        assertThat(portal.get("/api/v1/projects/" + active).status()).as("поточні проєкти замовника — разово").isEqualTo(200);

        body.put("code", "USR-C2");
        String later = admin.post("/api/v1/projects", body).str("id");
        assertThat(portal.get("/api/v1/projects/" + later).status()).as("новий — лише вручну").isEqualTo(404);
        assertThat(admin.post("/api/v1/users/" + rep.str("userId") + "/projects", Map.of("projectId", later)).status())
                .isEqualTo(200);
        assertThat(portal.get("/api/v1/projects/" + later).status()).isEqualTo(200);

        // Вимкнути — як будь-кого
        assertThat(admin.post("/api/v1/users/" + rep.str("userId") + "/disable", Map.of()).str("status")).isEqualTo("disabled");
    }

    @Test
    void personWithoutPhoneGetsLoginLater() {
        // Помічник без телефону: людина є (бригади, табель), увійти не може
        Response added = manager.post("/api/v1/users", Map.of("fullName", "Помічник Без Телефону", "role", "worker"));
        assertThat(added.status()).isEqualTo(201);
        assertThat(added.str("login")).isEqualTo("no_phone");
        assertThat(added.str("phone")).isNull();
        String path = "/api/v1/users/" + added.str("userId");
        assertThat(manager.get("/api/v1/personnel/" + added.str("personnelId")).str("fullName")).isEqualTo("Помічник Без Телефону");

        assertThat(manager.put(path + "/login", Map.of("phone", "+380679200001")).field("phone"))
                .as("телефон уже має інша людина").isEqualTo("phone_taken");
        Response opened = manager.put(path + "/login", Map.of("phone", "+38 (067) 920-00-20", "password", "helper-pass"));
        assertThat(opened.str("login")).isEqualTo("ok");
        assertThat(opened.str("phone")).isEqualTo("+380679200020");
        assertThat(TestApi.loggedIn(port, "+380679200020", "helper-pass").get("/api/v1/auth/me").str("company.role"))
                .isEqualTo("worker");
        assertThat(manager.put(path + "/login", Map.of("password", "another-pass")).str("error"))
                .as("пароль змінює сама людина").isEqualTo("password_set");
        assertThat(manager.put(path + "/login", Map.of("phone", "+380679200021")).field("phone")).isEqualTo("immutable");

        // Профіль у картці користувача
        Map<String, Object> profile = new java.util.HashMap<>();
        profile.put("fullName", "Помічник");
        profile.put("employmentType", "hired");
        profile.put("notes", "нічні зміни");
        Response saved = manager.put(path, profile);
        assertThat(saved.str("fullName")).isEqualTo("Помічник");
        assertThat(saved.str("employmentType")).isEqualTo("hired");
        assertThat(saved.str("notes")).isEqualTo("нічні зміни");
    }

    @Test
    void changeRoleDisableEnable() {
        String path = "/api/v1/users/" + workerId;
        assertThat(admin.put(path + "/role", Map.of("role", "manager")).str("role")).isEqualTo("manager");
        assertThat(admin.put(path + "/role", Map.of("role", "superuser")).field("role")).isEqualTo("invalid_option");

        assertThat(admin.post(path + "/disable", Map.of()).str("status")).isEqualTo("disabled");
        Response login = new TestApi(port).post("/api/v1/auth/login", Map.of("phone", "+380679200003", "password", PASSWORD));
        assertThat(login.at("company")).isNull();
        assertThat(admin.post(path + "/enable", Map.of()).str("status")).isEqualTo("active");
        assertThat(TestApi.loggedIn(port, "+380679200003", PASSWORD).get("/api/v1/auth/me").at("company")).isNotNull();
    }

    @Test
    void guards() {
        assertThat(helper.get("/api/v1/users").status()).as("staff.manage або personnel.manage").isEqualTo(403);
        assertThat(manager.get("/api/v1/users").status()).as("менеджер (personnel.manage) бачить людей").isEqualTo(200);
        assertThat(manager.post("/api/v1/users", Map.of("fullName", "Big Boss", "role", "director")).str("error"))
                .as("роль — не ширша за власні права").isEqualTo("role_exceeds_own");
        assertThat(manager.put("/api/v1/users/" + adminId + "/login", Map.of("password", "hacked-pass")).status())
                .isEqualTo(403);
        assertThat(admin.put("/api/v1/users/" + adminId + "/role", Map.of("role", "manager")).str("error"))
                .isEqualTo("cannot_change_self");
        assertThat(admin.put("/api/v1/users/" + portalId + "/role", Map.of("role", "manager")).field("role"))
                .as("представнику — лише роль замовника").isEqualTo("invalid_option");
        List<?> users = admin.get("/api/v1/users").list();
        assertThat(users).hasSizeGreaterThanOrEqualTo(2);
        assertThat(users).as("усі люди з входом: офіс, виконавці, портал").extracting(u -> (Object) ((Map<?, ?>) u).get("kind"))
                .contains("office", "portal");
    }

    @Test
    void userCardProjectsAndRoles() {
        // Картка: вид, ролі, проєкти; ім'я змінюється
        // Вид — за основною роллю (інший тест цього класу міняє її на офісну)
        Response card = admin.get("/api/v1/users/" + workerId);
        assertThat(card.str("kind")).isEqualTo("worker".equals(card.str("role")) ? "worker" : "office");
        assertThat(admin.get("/api/v1/users/" + portalId).str("kind")).isEqualTo("portal");
        assertThat(admin.put("/api/v1/users/" + workerId, Map.of("fullName", "  Іван Бурильник ")).str("fullName"))
                .isEqualTo("Іван Бурильник");

        java.util.Map<String, Object> body = new java.util.HashMap<>();
        body.put("code", "USR-1");
        body.put("name", "Users project");
        body.put("timeZone", "UTC");
        body.put("startDate", java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString());
        body.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", 720)));
        String project = admin.post("/api/v1/projects", body).str("id");

        String projects = "/api/v1/users/" + workerId + "/projects";
        assertThat(admin.get(projects).list()).isEmpty();
        assertThat(admin.post(projects, Map.of("projectId", project)).list()).hasSize(1);
        assertThat(admin.get("/api/v1/users/" + workerId).at("projects")).isEqualTo(1);
        assertThat(admin.delete(projects + "/" + project).list()).isEmpty();

        // Додаткова роль — у списку
        // Не «Менеджер»: інший тест може зробити його основною роллю, а основна в додаткових не дублюється
        admin.put("/api/v1/members/" + workerId + "/access", Map.of("extraRoles", List.of("head_manager"), "allProjects", true));
        Map<?, ?> row = admin.get("/api/v1/users").list().stream().map(u -> (Map<?, ?>) u)
                .filter(u -> workerId.toString().equals(u.get("userId"))).findFirst().orElseThrow();
        assertThat(row.get("extraRoles").toString()).contains("head_manager");
        assertThat(row.get("allProjects")).isEqualTo(true);
        // Менеджер (personnel.manage) бачить картку, але роль, ширшу за свою, не видасть
        assertThat(manager.get("/api/v1/users/" + workerId).status()).isEqualTo(200);
        assertThat(manager.put("/api/v1/members/" + workerId + "/access",
                Map.of("extraRoles", List.of("head_manager", "director"), "allProjects", true)).status()).isEqualTo(403);
    }
}
