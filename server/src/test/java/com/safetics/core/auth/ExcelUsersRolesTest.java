package com.safetics.core.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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
import com.safetics.core.export.TableExport;
import com.safetics.core.export.TableImport;
import com.safetics.projects.ProjectFixtures;

/**
 * Користувачі й ролі через Excel: шаблон з наявними записами, перевірка (нічого не пише), запис, помилки рядків,
 * файл без змін — «без змін», правила картки (телефон не змінюється, роль порталу — ні), права.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ExcelUsersRolesTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "excel-users-password";

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    TestApi admin;
    TestApi worker;
    String projectCode = "XLS-A";
    String projectId;

    @BeforeAll
    void setUp() {
        UUID company = addCompany("Excel Users Co");
        String hash = passwordEncoder.encode(PASSWORD);
        addMember(company, "+380661110001", hash, "admin");
        addMember(company, "+380661110002", hash, "worker");
        admin = TestApi.loggedIn(port, "+380661110001", PASSWORD);
        worker = TestApi.loggedIn(port, "+380661110002", PASSWORD);
        admin.post("/api/v1/asset-types/install-template", Map.of("templateKey", "exploration-drilling"));
        String customer = admin.post("/api/v1/customers", Map.of("name", "Excel Customer")).str("id");
        projectId = admin.post("/api/v1/projects", ProjectFixtures.project(projectCode, customer)).str("id");
    }

    @Test
    void usersFromExcel() throws Exception {
        TestApi.Raw template = admin.raw("/api/v1/users/import-template?lang=uk");
        assertThat(template.status()).isEqualTo(200);
        TableImport.Sheet sheet = TableImport.read(template.body(), "users.xlsx");
        assertThat(sheet.header()).containsExactly("ID", "ПІБ", "Телефон", "Пароль", "Роль", "Додаткові ролі", "Посада", "Зайнятість",
                "Організація", "Примітки", "Статус", "Усі проєкти", "Проєкти");
        assertThat(sheet.rows().stream().map(r -> r.get(2)).toList()).contains("+380661110001", "+380661110002");

        // Той самий файл назад — нічого не змінюється
        Response same = admin.upload("/api/v1/users/import?dryRun=true", "users.xlsx", template.body());
        assertThat(same.status()).as(same.toString()).isEqualTo(200);
        assertThat(same.at("unchanged")).as(same.toString()).isEqualTo(sheet.rows().size());
        assertThat(same.at("updated")).isEqualTo(0);

        String csv = """
                ID;ПІБ;Телефон;Пароль;Роль;Додаткові ролі;Посада;Зайнятість;Організація;Примітки;Статус;Усі проєкти;Проєкти
                ;Excel Driller;+380661110010;excel-pass-1;Виконавець;;Бурильник;Субпідрядник;Drill Co;;активний;ні;XLS-A
                ;Bad Role;;;Невідома;;;;;;;;
                ;Portal Person;;;Представник замовника;;;;;;;;
                ;No Project;;;Виконавець;;;;;;;;NOPE
                """;
        Response check = admin.upload("/api/v1/users/import?dryRun=true", "users.csv", csv.getBytes(StandardCharsets.UTF_8));
        assertThat(check.status()).as(check.toString()).isEqualTo(200);
        assertThat(check.at("created")).isEqualTo(1);
        assertThat(check.at("failed")).isEqualTo(3);
        List<?> rows = (List<?>) check.at("rows");
        assertThat(((Map<?, ?>) ((Map<?, ?>) rows.get(1)).get("errors")).get("role")).isEqualTo("invalid_option");
        assertThat(((Map<?, ?>) rows.get(1)).get("detail")).isEqualTo("Невідома");
        assertThat(((Map<?, ?>) ((Map<?, ?>) rows.get(2)).get("errors")).get("role")).isEqualTo("invalid_option");
        assertThat(((Map<?, ?>) ((Map<?, ?>) rows.get(3)).get("errors")).get("projects")).isEqualTo("not_found");
        assertThat(user("Excel Driller")).as("перевірка нічого не пише").isNull();

        Response applied = admin.upload("/api/v1/users/import?dryRun=false", "users.csv", csv.getBytes(StandardCharsets.UTF_8));
        assertThat(applied.at("applied")).isEqualTo(true);
        Map<?, ?> driller = user("Excel Driller");
        assertThat(driller).isNotNull();
        assertThat(driller.get("login")).isEqualTo("ok");
        assertThat(driller.get("role")).isEqualTo("worker");
        assertThat(driller.get("employmentType")).isEqualTo("subcontractor");
        assertThat(driller.get("organization")).isEqualTo("Drill Co");
        assertThat(driller.get("positionId")).isNotNull();
        String drillerId = driller.get("userId").toString();
        assertThat(((Map<?, ?>) admin.get("/api/v1/users/" + drillerId + "/projects").list().getFirst()).get("code"))
                .isEqualTo(projectCode);
        assertThat(TestApi.loggedIn(port, "+380661110010", "excel-pass-1").get("/api/v1/projects/" + projectId).status())
                .as("вхід і доступ до проєкту").isEqualTo(200);

        // Зміни через шаблон: додаткова роль, «Усі проєкти», без проєктів, вимкнути
        TableImport.Sheet export = TableImport.read(admin.raw("/api/v1/users/import-template?lang=uk").body(), "users.xlsx");
        List<List<Object>> changed = new ArrayList<>();
        for (List<String> row : export.rows()) {
            List<Object> copy = new ArrayList<>(row);
            while (copy.size() < export.header().size()) {
                copy.add("");
            }
            if (drillerId.equals(row.getFirst())) {
                copy.set(5, "Менеджер");
                copy.set(10, "вимкнений");
                copy.set(11, "так");
                copy.set(12, "");
            }
            changed.add(copy);
        }
        byte[] xlsx = TableExport.xlsx(new TableExport.Table(export.header(), changed), "Користувачі");
        Response update = admin.upload("/api/v1/users/import?dryRun=false", "users.xlsx", xlsx);
        assertThat(update.at("updated")).as(update.toString()).isEqualTo(1);
        assertThat(update.at("failed")).isEqualTo(0);
        Map<?, ?> after = user("Excel Driller");
        assertThat(after.get("status")).isEqualTo("disabled");
        assertThat(after.get("extraRoles")).isEqualTo(List.of("manager"));
        // Позначка «Усі проєкти» збережена (діє лише для активних — у списку вимкненого false)
        assertThat(admin.get("/api/v1/members/" + drillerId + "/access").at("allProjects")).isEqualTo(true);
        assertThat(admin.get("/api/v1/users/" + drillerId + "/projects").list()).isEmpty();
        assertThat(admin.upload("/api/v1/users/import?dryRun=true", "users.xlsx", xlsx).at("unchanged"))
                .isEqualTo(changed.size());

        // Телефон, який уже є, не змінюється
        String phoneCsv = """
                ID;ПІБ;Телефон;Пароль;Роль;Додаткові ролі;Посада;Зайнятість;Організація;Примітки;Статус;Усі проєкти;Проєкти
                %s;Excel Driller;+380661110011;;Виконавець;Менеджер;Бурильник;Субпідрядник;Drill Co;;вимкнений;так;
                """.formatted(drillerId);
        Response phone = admin.upload("/api/v1/users/import?dryRun=true", "users.csv", phoneCsv.getBytes(StandardCharsets.UTF_8));
        assertThat(((Map<?, ?>) ((Map<?, ?>) ((List<?>) phone.at("rows")).getFirst()).get("errors")).get("phone"))
                .isEqualTo("immutable");

        assertThat(admin.upload("/api/v1/users/import", "users.csv", "A;B\n1;2\n".getBytes(StandardCharsets.UTF_8))
                .field("file")).isEqualTo("missing_columns");
        assertThat(worker.raw("/api/v1/users/import-template").status()).isEqualTo(403);
        assertThat(worker.upload("/api/v1/users/import", "users.csv", csv.getBytes(StandardCharsets.UTF_8)).status())
                .isEqualTo(403);
    }

    @Test
    void rolesFromExcel() throws Exception {
        TestApi.Raw template = admin.raw("/api/v1/roles/import-template?lang=uk");
        assertThat(template.status()).isEqualTo(200);
        TableImport.Sheet sheet = TableImport.read(template.body(), "roles.xlsx");
        assertThat(sheet.header().subList(0, 2)).containsExactly("Назва", "Основа");
        assertThat(sheet.header()).anyMatch(h -> h.endsWith("(client.create)"));
        assertThat(sheet.rows().stream().map(r -> r.getFirst()).toList()).contains("Адмін", "Менеджер", "Виконавець");

        Response same = admin.upload("/api/v1/roles/import?dryRun=true", "roles.xlsx", template.body());
        assertThat(same.at("unchanged")).as(same.toString()).isEqualTo(sheet.rows().size());

        String csv = """
                Назва;Основа;client.create;report.review
                Менеджер;;так;
                Інженер Excel;Менеджер;так;
                Нова роль;Адмін;;
                Адмін;;;
                Виконавець;;;так
                """;
        Response check = admin.upload("/api/v1/roles/import?dryRun=true", "roles.csv", csv.getBytes(StandardCharsets.UTF_8));
        assertThat(check.status()).as(check.toString()).isEqualTo(200);
        assertThat(check.at("created")).as(check.toString()).isEqualTo(1);
        assertThat(check.at("updated")).isEqualTo(1);
        assertThat(check.at("failed")).isEqualTo(3);
        List<?> rows = (List<?>) check.at("rows");
        assertThat(((Map<?, ?>) ((Map<?, ?>) rows.get(2)).get("errors")).get("baseCode")).isEqualTo("invalid_option");
        assertThat(((Map<?, ?>) ((Map<?, ?>) rows.get(3)).get("errors")).get("row")).isEqualTo("role_not_editable");
        assertThat(((Map<?, ?>) ((Map<?, ?>) rows.get(4)).get("errors")).get("permissions")).isEqualTo("not_for_role_kind");
        assertThat(role("Інженер Excel")).as("перевірка нічого не пише").isNull();

        Response applied = admin.upload("/api/v1/roles/import?dryRun=false", "roles.csv", csv.getBytes(StandardCharsets.UTF_8));
        assertThat(applied.at("applied")).isEqualTo(true);
        assertThat(role("manager").get("permissions").toString()).contains("client.create");
        Map<?, ?> engineer = role("Інженер Excel");
        assertThat(engineer.get("baseCode")).isEqualTo("manager");
        assertThat(engineer.get("permissions")).isEqualTo(List.of("client.create"));

        assertThat(worker.upload("/api/v1/roles/import", "roles.csv", csv.getBytes(StandardCharsets.UTF_8)).status())
                .isEqualTo(403);
    }

    private Map<?, ?> user(String name) {
        return admin.get("/api/v1/users").list().stream().map(u -> (Map<?, ?>) u)
                .filter(u -> name.equals(u.get("fullName"))).findFirst().orElse(null);
    }

    /** За кодом стандартної ролі або назвою власної. */
    private Map<?, ?> role(String key) {
        return admin.get("/api/v1/roles").list().stream().map(r -> (Map<?, ?>) r)
                .filter(r -> key.equals(r.get("code")) || key.equals(r.get("name"))).findFirst().orElse(null);
    }
}
