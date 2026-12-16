package com.safetics.services;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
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
import com.safetics.core.export.TableImport;

/**
 * Імпорт послуг: шаблон на проєкт × тип (колонки замовника, одиниці, відповідального, поля типу), перевірка
 * рядків (невідоме значення списку, поле типу, правила «Нової послуги»), dryRun нічого не створює, запис —
 * номер, замовник, робоча одиниця й головна задача.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ServiceImportTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "service-import-password";

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    TestApi admin;
    String project;
    String holeType;

    @BeforeAll
    void setUp() {
        UUID company = addCompany("Service Import Co");
        addMember(company, "+380679999201", passwordEncoder.encode(PASSWORD), "admin");
        admin = TestApi.loggedIn(port, "+380679999201", PASSWORD);
        admin.post("/api/v1/asset-types/install-template", Map.of("templateKey", "exploration-drilling"));
        holeType = admin.get("/api/v1/service-types").list().stream().<Map<?, ?>>map(t -> (Map<?, ?>) t)
                .filter(t -> "drill_hole".equals(t.get("code"))).findFirst().orElseThrow().get("id").toString();
        String rigType = admin.get("/api/v1/asset-types").list().stream().<Map<?, ?>>map(t -> (Map<?, ?>) t)
                .filter(t -> "drill_rig".equals(t.get("code"))).findFirst().orElseThrow().get("id").toString();
        admin.post("/api/v1/customers", Map.of("name", "Ферма Перша"));

        // Постійний проєкт без замовника — у шаблоні є колонка «Замовник»
        Map<String, Object> body = new HashMap<>();
        body.put("code", "SI-P");
        body.put("name", "Service import");
        body.put("timeZone", "UTC");
        body.put("startDate", LocalDate.now(ZoneOffset.UTC).minusDays(30).toString());
        body.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", 720)));
        project = admin.post("/api/v1/projects", body).str("id");
        String rig = admin.post("/api/v1/assets", Map.of("typeId", rigType, "code", "RIG-SI", "attributes", Map.of("model", "LF90")))
                .str("id");
        admin.post("/api/v1/projects/" + project + "/equipment-assignments",
                Map.of("assetId", rig, "startDate", LocalDate.now(ZoneOffset.UTC).minusDays(30).toString()));
    }

    @Test
    void templateAndImport() {
        TestApi.Raw template = admin.raw("/api/v1/projects/" + project + "/services/import-template?typeId=" + holeType + "&lang=uk");
        assertThat(template.status()).isEqualTo(200);
        TableImport.Sheet sheet = TableImport.read(template.body(), "services.xlsx");
        assertThat(sheet.header()).startsWith("Назва", "Замовник", "План: початок", "План: завершення", "Обсяг за договором",
                "Відповідальний", "Робоча одиниця");
        assertThat(sheet.header()).contains("Проєктна глибина", "Типорозмір");

        String start = LocalDate.now(ZoneOffset.UTC).plusDays(40).format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy"));
        String end = LocalDate.now(ZoneOffset.UTC).plusDays(42).format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy"));
        String csv = "Назва;Замовник;План: початок;План: завершення;Робоча одиниця;Відповідальний;Проєктна глибина;Типорозмір\n"
                + "Свердловина А;ферма перша;" + start + ";" + end + ";RIG-SI;;150;hq\n"
                + "Свердловина Б;Невідомий;;;;;100;HQ\n"
                + "Свердловина В;Ферма Перша;;;;;100;ZZ\n"
                + "Свердловина Г;Ферма Перша;;;;;;\n";
        byte[] bytes = csv.getBytes(StandardCharsets.UTF_8);
        String path = "/api/v1/projects/" + project + "/services/import?typeId=" + holeType;

        Response check = admin.upload(path + "&dryRun=true", "services.csv", bytes);
        assertThat(check.status()).as(check.toString()).isEqualTo(200);
        assertThat(check.at("created")).as(check.toString()).isEqualTo(1);
        assertThat(check.at("failed")).isEqualTo(3);
        List<?> rows = (List<?>) check.at("rows");
        assertThat(((Map<?, ?>) ((Map<?, ?>) rows.get(1)).get("errors")).get("customer")).isEqualTo("invalid_option");
        assertThat(((Map<?, ?>) rows.get(1)).get("detail")).isEqualTo("Невідомий");
        assertThat(((Map<?, ?>) ((Map<?, ?>) rows.get(2)).get("errors")).get("attributes.coreSize")).isEqualTo("invalid_option");
        assertThat(((Map<?, ?>) ((Map<?, ?>) rows.get(3)).get("errors")).get("attributes.plannedDepth"))
                .as("правило «Нової послуги»").isEqualTo("required");
        assertThat(admin.get("/api/v1/projects/" + project + "/services").list()).as("перевірка нічого не створює").isEmpty();

        Response applied = admin.upload(path + "&dryRun=false", "services.csv", bytes);
        assertThat(applied.at("created")).as(applied.toString()).isEqualTo(1);
        List<Map<?, ?>> services = admin.get("/api/v1/projects/" + project + "/services").list().stream()
                .<Map<?, ?>>map(s -> (Map<?, ?>) s).toList();
        assertThat(services).hasSize(1);
        Map<?, ?> service = services.getFirst();
        assertThat(service.get("name")).isEqualTo("Свердловина А");
        assertThat(service.get("code")).isEqualTo("DH-001");
        assertThat(service.get("customerName")).isEqualTo("Ферма Перша");
        assertThat(service.get("assetCode")).isEqualTo("RIG-SI");
        assertThat(service.get("mainTaskId")).isNotNull();
        assertThat(((Map<?, ?>) service.get("attributes")).get("coreSize")).isEqualTo("HQ");

        assertThat(admin.upload(path, "services.csv", "Щось;Інше\n1;2\n".getBytes(StandardCharsets.UTF_8)).field("file"))
                .isEqualTo("missing_columns");
    }
}
