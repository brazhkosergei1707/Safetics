package com.safetics.projects;

import static com.safetics.projects.ProjectFixtures.project;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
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
 * Закриття проєкту: дата кінця (не раніше початку й останньої зміни, не пізніше сьогодні), усі задачі закриті
 * (або «скасувати всі відкриті» з коментарем); звільняє людей і обладнання — з наступного дня після кінця.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProjectCloseTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "close-test-password";

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    TestApi admin;
    /** Виконавців заводить головний менеджер (адмін не має personnel.manage) */
    TestApi hr;
    String driller;
    String helper;
    String rig;
    String rigType;

    @BeforeAll
    void setUp() {
        UUID company = addCompany("Close Co");
        addMember(company, "+380679800001", passwordEncoder.encode(PASSWORD), "admin");
        addMember(company, "+380679800099", passwordEncoder.encode(PASSWORD), "head_manager");
        admin = TestApi.loggedIn(port, "+380679800001", PASSWORD);
        hr = TestApi.loggedIn(port, "+380679800099", PASSWORD);
        admin.post("/api/v1/asset-types/install-template", Map.of("templateKey", "exploration-drilling"));
        String position = admin.get("/api/v1/positions").list().stream().<Map<?, ?>>map(p -> (Map<?, ?>) p)
                .filter(p -> "driller".equals(p.get("code"))).findFirst().orElseThrow().get("id").toString();
        rigType = admin.get("/api/v1/asset-types").list().stream().<Map<?, ?>>map(t -> (Map<?, ?>) t)
                .filter(t -> "drill_rig".equals(t.get("code"))).findFirst().orElseThrow().get("id").toString();
        driller = hr.post("/api/v1/personnel", Map.of("fullName", "Close Driller", "positionId", position)).str("id");
        helper = hr.post("/api/v1/personnel", Map.of("fullName", "Close Helper", "positionId", position)).str("id");
        rig = admin.post("/api/v1/assets", Map.of("typeId", rigType, "code", "RIG-CL", "attributes", Map.of("model", "LF90")))
                .str("id");
    }

    @Test
    void closingReleasesPeopleAndEquipment() {
        String customer = admin.post("/api/v1/customers", Map.of("name", "Close Customer")).str("id");
        String first = admin.post("/api/v1/projects", project("CL-A", customer)).str("id");
        String second = admin.post("/api/v1/projects", project("CL-B", customer)).str("id");
        String past = LocalDate.now().minusDays(10).toString();
        admin.post(path(first, "personnel-assignments"), Map.of("personnelId", driller, "startDate", past));
        admin.post(path(first, "personnel-assignments"),
                Map.of("personnelId", helper, "startDate", LocalDate.now().plusDays(5).toString()));
        admin.post(path(first, "equipment-assignments"), Map.of("assetId", rig, "startDate", past));

        String lastDay = LocalDate.now().minusDays(1).toString();
        Response closed = admin.post("/api/v1/projects/" + first + "/close", Map.of("endDate", lastDay));
        assertThat(closed.str("status")).isEqualTo("closed");
        assertThat(closed.str("endDate")).isEqualTo(lastDay);

        List<Map<?, ?>> people = admin.get(path(first, "personnel-assignments")).list().stream()
                .<Map<?, ?>>map(a -> (Map<?, ?>) a).toList();
        assertThat(people).as("майбутнє призначення видалено").hasSize(1);
        assertThat(people.getFirst().get("endDate")).isEqualTo(lastDay);
        List<Map<?, ?>> equipment = admin.get(path(first, "equipment-assignments")).list().stream()
                .<Map<?, ?>>map(a -> (Map<?, ?>) a).toList();
        assertThat(equipment.getFirst().get("endDate")).isEqualTo(lastDay);

        // З наступного дня після кінця — уже на іншому проєкті
        String today = LocalDate.parse(lastDay).plusDays(1).toString();
        Map<String, Object> person = new HashMap<>(Map.of("personnelId", driller, "startDate", today));
        assertThat(admin.post(path(second, "personnel-assignments"), person).status()).isEqualTo(201);
        assertThat(admin.post(path(second, "equipment-assignments"), Map.of("assetId", rig, "startDate", today)).status())
                .isEqualTo(201);
    }

    @Test
    void closingNeedsEndDateAndNoOpenTasks() {
        String customer = admin.post("/api/v1/customers", Map.of("name", "Open Tasks Customer")).str("id");
        String id = admin.post("/api/v1/projects", project("CL-T", customer)).str("id");
        String start = admin.get("/api/v1/projects/" + id).str("startDate");
        assertThat(admin.post(close(id), Map.of()).status()).as("дата кінця обов'язкова").isEqualTo(400);
        assertThat(admin.post(close(id), Map.of("endDate", LocalDate.parse(start).minusDays(1).toString())).field("endDate"))
                .isEqualTo("before_start");
        assertThat(admin.post(close(id), Map.of("endDate", LocalDate.now().plusDays(5).toString())).field("endDate"))
                .isEqualTo("in_future");

        // Остання зміна — сьогодні: кінець не раніше
        String unit = admin.post("/api/v1/assets", Map.of("typeId", rigType, "code", "RIG-CT", "attributes", Map.of("model", "LF90")))
                .str("id");
        admin.post(path(id, "equipment-assignments"), Map.of("assetId", unit, "startDate", start));
        String shiftDate = LocalDate.now().minusDays(1).toString();
        assertThat(admin.post(path(id, "shifts"), Map.of("assetId", unit, "date", shiftDate, "shiftCode", "day")).status())
                .isEqualTo(201);
        assertThat(admin.post(close(id), Map.of("endDate", LocalDate.parse(shiftDate).minusDays(1).toString())).field("endDate"))
                .isEqualTo("before_last_shift");

        // Відкриті задачі (зміна, послуга) не дають закрити
        String holeType = admin.get("/api/v1/service-types").list().stream().<Map<?, ?>>map(t -> (Map<?, ?>) t)
                .filter(t -> "drill_hole".equals(t.get("code"))).findFirst().orElseThrow().get("id").toString();
        Response service = admin.post(path(id, "services"), Map.of("typeId", holeType, "code", "CT-BH1",
                "attributes", Map.of("plannedDepth", 100)));
        assertThat(service.status()).isEqualTo(201);
        Response blocked = admin.post(close(id), Map.of("endDate", shiftDate));
        assertThat(blocked.status()).isEqualTo(409);
        assertThat(blocked.str("error")).isEqualTo("project_has_open_tasks");
        assertThat(blocked.str("fields.count")).isEqualTo("3");
        Response open = admin.get(path(id, "open-tasks"));
        assertThat(((Number) open.at("total")).intValue()).isEqualTo(3);
        assertThat(((List<?>) open.at("items")).stream().map(t -> (Object) ((Map<?, ?>) t).get("typeCode")).toList())
                .contains("shift_checklist", "shift_report", "drilling");
        assertThat(admin.get("/api/v1/projects/" + id).str("status")).isEqualTo("active");

        // Скасувати всі відкриті: коментар обов'язковий і йде в історію; послуга скасовується
        assertThat(admin.post(path(id, "cancel-open-tasks"), Map.of("comment", " ")).status()).isEqualTo(400);
        Response cancelled = admin.post(path(id, "cancel-open-tasks"), Map.of("comment", "Проєкт завершено"));
        assertThat(cancelled.at("cancelled")).isEqualTo(3);
        assertThat(admin.get("/api/v1/services/" + service.str("id")).str("status")).isEqualTo("cancelled");
        assertThat(admin.get("/api/v1/tasks/" + service.str("mainTaskId") + "/history").list().toString())
                .contains("Проєкт завершено");
        assertThat(((Number) admin.get(path(id, "open-tasks")).at("total")).intValue()).isZero();
        Response closed = admin.post(close(id), Map.of("endDate", shiftDate));
        assertThat(closed.str("status")).isEqualTo("closed");
        assertThat(closed.str("endDate")).isEqualTo(shiftDate);
    }

    private static String close(String projectId) {
        return "/api/v1/projects/" + projectId + "/close";
    }

    private static String path(String projectId, String what) {
        return "/api/v1/projects/" + projectId + "/" + what;
    }
}
