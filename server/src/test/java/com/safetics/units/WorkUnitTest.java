package com.safetics.units;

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
 * Робочі одиниці (V35): тип одиниці виконує типи послуг (одна основна), послуга з робочою одиницею — смуга
 * в календарі одиниці, сувора перевірка «тип одиниці виконує тип послуги», задачі зміни — за налаштуваннями
 * типу (чек-лист — якщо є пункти, рапорт — прапорець), задачі «Бурова на проєкті» немає.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WorkUnitTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "unit-test-password";

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    TestApi admin;
    String project;
    String rigType;
    String holeType;
    String inspectionType;
    String rig;

    @BeforeAll
    void setUp() {
        UUID company = addCompany("Units Co");
        String hash = passwordEncoder.encode(PASSWORD);
        addMember(company, "+380679980001", hash, "admin");
        admin = TestApi.loggedIn(port, "+380679980001", PASSWORD);
        admin.post("/api/v1/asset-types/install-template", Map.of("templateKey", "exploration-drilling"));
        rigType = id(admin.get("/api/v1/asset-types").list(), "drill_rig");
        holeType = id(admin.get("/api/v1/service-types").list(), "drill_hole");
        Response inspection = admin.post("/api/v1/service-types",
                Map.of("code", "inspection", "name", Map.of("uk", "Огляд свердловини"), "fields", List.of()));
        assertThat(inspection.status()).isEqualTo(201);
        inspectionType = inspection.str("id");

        Map<String, Object> body = new HashMap<>();
        body.put("code", "WU-A");
        body.put("name", "Units project");
        body.put("customerId", admin.post("/api/v1/customers", Map.of("name", "Units Customer")).str("id"));
        body.put("timeZone", "UTC");
        body.put("startDate", today().minusDays(30).toString());
        body.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", 720)));
        project = admin.post("/api/v1/projects", body).str("id");
        rig = admin.post("/api/v1/assets", Map.of("typeId", rigType, "code", "RIG-WU",
                "attributes", Map.of("model", "LF90", "engineHours", 1000))).str("id");
        admin.post("/api/v1/projects/" + project + "/equipment-assignments",
                Map.of("assetId", rig, "startDate", today().minusDays(20).toString()));
    }

    @Test
    void unitTypeHasMainAndAdditionalServices() {
        Map<?, ?> drillRig = type(rigType);
        List<?> services = (List<?>) drillRig.get("services");
        assertThat(services).hasSize(1);
        assertThat(((Map<?, ?>) services.getFirst()).get("code")).isEqualTo("drill_hole");
        assertThat(((Map<?, ?>) services.getFirst()).get("main")).isEqualTo(true);
        assertThat(drillRig.get("shiftReport")).isEqualTo(true);

        assertThat(admin.post("/api/v1/asset-types", unitType("team_a", List.of())).field("services"))
                .isEqualTo("main_required");
        assertThat(admin.post("/api/v1/asset-types", unitType("team_b",
                List.of(link(holeType, true), link(inspectionType, true)))).field("services")).isEqualTo("main_duplicate");
        assertThat(admin.post("/api/v1/asset-types", unitType("team_c", List.of(link(UUID.randomUUID().toString(), true))))
                .field("services[0].serviceTypeId")).isEqualTo("not_found");
        Map<String, Object> auxiliary = unitType("trailer", List.of(link(holeType, true)));
        auxiliary.put("category", "auxiliary");
        assertThat(admin.post("/api/v1/asset-types", auxiliary).field("services")).isEqualTo("not_allowed");

        // Основна + додаткова
        Response team = admin.post("/api/v1/asset-types", unitType("survey_team",
                List.of(link(inspectionType, true), link(holeType, false))));
        assertThat(team.status()).isEqualTo(201);
        assertThat(((List<?>) team.at("services")).stream().map(s -> (Object) ((Map<?, ?>) s).get("code")).toList())
                .containsExactly("inspection", "drill_hole");
    }

    @Test
    void serviceWithUnitIsCalendarBar() {
        LocalDate d = today().plusDays(5);
        Map<String, Object> noDates = serviceBody("WU-BH0", holeType);
        noDates.put("assetId", rig);
        assertThat(admin.post(services(), noDates).field("plannedStart")).isEqualTo("required");

        Map<String, Object> wrong = serviceBody("WU-IN1", inspectionType);
        wrong.put("assetId", rig);
        wrong.put("plannedStart", d.toString());
        assertThat(admin.post(services(), wrong).field("assetId")).isEqualTo("service_not_supported");

        Map<String, Object> body = serviceBody("WU-BH1", holeType);
        body.put("assetId", rig);
        body.put("plannedStart", d.toString());
        body.put("plannedEnd", d.plusDays(2).toString());
        Response created = admin.post(services(), body);
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.str("assetId")).isEqualTo(rig);
        assertThat(created.str("assetCode")).isEqualTo("RIG-WU");
        assertThat(created.str("assetStart")).isEqualTo(d.toString());
        assertThat(created.at("datesFromPlan")).isEqualTo(true);
        assertThat(admin.get("/api/v1/tasks/" + created.str("mainTaskId")).str("assetId")).isEqualTo(rig);
        Response view = admin.get("/api/v1/projects/" + project + "/plan?from=" + d + "&to=" + d.plusDays(5));
        assertThat(((List<?>) view.at("items")).stream().map(i -> (Object) ((Map<?, ?>) i).get("serviceCode")).toList())
                .contains("WU-BH1");

        // Перенести смугу з форми послуги
        Map<String, Object> update = updateBody(created, d.plusDays(1), d.plusDays(3), rig);
        Response moved = admin.put("/api/v1/services/" + created.str("id"), update);
        assertThat(moved.status()).isEqualTo(200);
        assertThat(moved.str("assetStart")).isEqualTo(d.plusDays(1).toString());
        assertThat(moved.str("plannedStart")).isEqualTo(d.plusDays(1).toString());
        assertThat(moved.str("plannedEnd")).isEqualTo(d.plusDays(3).toString());

        // Прибрати одиницю: послуга зникає з календаря, задача лишається
        Response cleared = admin.put("/api/v1/services/" + created.str("id"), updateBody(moved, d.plusDays(1), d.plusDays(3), null));
        assertThat(cleared.status()).isEqualTo(200);
        assertThat(cleared.str("assetId")).isNull();
        assertThat(cleared.at("datesFromPlan")).isEqualTo(false);
        assertThat(admin.get("/api/v1/tasks/" + created.str("mainTaskId")).str("assetId")).isNull();

        // Календар і задача послуги — та сама перевірка
        Response inspection = admin.post(services(), serviceBody("WU-IN2", inspectionType));
        Map<String, Object> plan = new HashMap<>();
        plan.put("assetId", rig);
        plan.put("serviceId", inspection.str("id"));
        plan.put("startDate", d.toString());
        plan.put("endDate", d.toString());
        assertThat(admin.post("/api/v1/projects/" + project + "/plan", plan).field("assetId"))
                .isEqualTo("service_not_supported");
        // Окрема задача послуги (тип без керування статусом послуги)
        Map<String, Object> visitType = new HashMap<>();
        visitType.put("code", "unit_visit");
        visitType.put("name", Map.of("uk", "Виїзд"));
        visitType.put("subjectKind", "service");
        visitType.put("statuses", List.of(Map.of("code", "new", "label", Map.of("uk", "Нова"), "category", "new"),
                Map.of("code", "done", "label", Map.of("uk", "Готово"), "category", "done")));
        Map<String, Object> task = new HashMap<>(Map.of("title", "Огляд", "serviceId", inspection.str("id"),
                "assetId", rig, "plannedStart", d.toString(), "attributes", Map.of()));
        task.put("typeId", admin.post("/api/v1/task-types", visitType).str("id"));
        assertThat(admin.post("/api/v1/projects/" + project + "/tasks", task).field("assetId"))
                .isEqualTo("service_not_supported");
    }

    @Test
    void shiftTasksFollowUnitTypeSettings() {
        // Тип без пунктів чек-листа й без рапорту: зміна без задач
        Map<String, Object> body = unitType("inspection_crew", List.of(link(inspectionType, true)));
        body.put("shiftReport", false);
        Response crewType = admin.post("/api/v1/asset-types", body);
        assertThat(crewType.status()).isEqualTo(201);
        String crew = admin.post("/api/v1/assets", Map.of("typeId", crewType.str("id"), "code", "INS-1",
                "attributes", Map.of())).str("id");
        admin.post("/api/v1/projects/" + project + "/equipment-assignments",
                Map.of("assetId", crew, "startDate", today().minusDays(20).toString()));
        assertThat(shiftTasks(crew, today().minusDays(3))).isEmpty();

        // Рапорт увімкнено: лише рапорт, нічим не заблокований
        body.put("shiftReport", true);
        assertThat(admin.put("/api/v1/asset-types/" + crewType.str("id"), body).status()).isEqualTo(200);
        List<Map<?, ?>> tasks = shiftTasks(crew, today().minusDays(2));
        assertThat(tasks).extracting(t -> (Object) t.get("typeCode")).containsExactly("shift_report");
        Response report = admin.get("/api/v1/tasks/" + tasks.getFirst().get("id"));
        assertThat(report.at("openBlockers")).isEqualTo(0);
        assertThat(report.str("parentId")).isNull();

        // Бурова з чек-листом: чек-лист і рапорт, без батьківської задачі
        List<Map<?, ?>> rigTasks = shiftTasks(rig, today().minusDays(2));
        assertThat(rigTasks).extracting(t -> (Object) t.get("typeCode")).containsExactlyInAnyOrder("shift_checklist", "shift_report");
        String reportTask = rigTasks.stream().filter(t -> "shift_report".equals(t.get("typeCode"))).findFirst()
                .orElseThrow().get("id").toString();
        assertThat(admin.get("/api/v1/tasks/" + reportTask).at("openBlockers")).isEqualTo(1);
        assertThat(admin.get("/api/v1/tasks/" + reportTask).str("parentId")).isNull();
        assertThat(admin.get("/api/v1/projects/" + project + "/tasks").list().stream()
                .map(t -> (Object) ((Map<?, ?>) t).get("typeCode")).toList()).doesNotContain("rig_on_project");
    }

    @Test
    void deleteShiftRemovesItsTasks() {
        Response shift = admin.post("/api/v1/projects/" + project + "/shifts",
                Map.of("assetId", rig, "date", today().minusDays(6).toString(), "shiftCode", "day"));
        assertThat(shift.status()).isEqualTo(201);
        String id = shift.str("id");
        List<String> taskIds = ((List<?>) admin.get("/api/v1/shifts/" + id).at("tasks")).stream()
                .map(t -> ((Map<?, ?>) t).get("id").toString()).toList();
        assertThat(taskIds).hasSize(2);
        assertThat(admin.delete("/api/v1/shifts/" + id).status()).isEqualTo(204);
        assertThat(admin.get("/api/v1/shifts/" + id).status()).isEqualTo(404);
        for (String task : taskIds) {
            assertThat(admin.get("/api/v1/tasks/" + task).status()).as("задачі зміни видалено").isEqualTo(404);
        }

        // Поданий чек-лист — видалити не можна
        String second = admin.post("/api/v1/projects/" + project + "/shifts",
                Map.of("assetId", rig, "date", today().minusDays(7).toString(), "shiftCode", "day")).str("id");
        List<Map<String, Object>> answers = ((List<?>) type(rigType).get("checklist")).stream()
                .map(item -> Map.<String, Object>of("key", ((Map<?, ?>) item).get("key"), "result", "pass")).toList();
        assertThat(admin.post("/api/v1/shifts/" + second + "/checklist", Map.of("answers", answers)).status()).isEqualTo(200);
        Response refused = admin.delete("/api/v1/shifts/" + second);
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.str("error")).isEqualTo("checklist_submitted");
    }

    // ---------------------------------------------------------------- допоміжне

    private List<Map<?, ?>> shiftTasks(String asset, LocalDate date) {
        Response shift = admin.post("/api/v1/projects/" + project + "/shifts",
                Map.of("assetId", asset, "date", date.toString(), "shiftCode", "day"));
        assertThat(shift.status()).isEqualTo(201);
        return ((List<?>) admin.get("/api/v1/shifts/" + shift.str("id")).at("tasks")).stream()
                .<Map<?, ?>>map(t -> (Map<?, ?>) t).toList();
    }

    private Map<?, ?> type(String id) {
        return admin.get("/api/v1/asset-types").list().stream().<Map<?, ?>>map(t -> (Map<?, ?>) t)
                .filter(t -> id.equals(t.get("id"))).findFirst().orElseThrow();
    }

    private static Map<String, Object> unitType(String code, List<Map<String, Object>> services) {
        Map<String, Object> body = new HashMap<>();
        body.put("code", code);
        body.put("name", Map.of("uk", code));
        body.put("category", "primary");
        body.put("fields", List.of());
        body.put("statuses", List.of(Map.of("code", "active", "label", Map.of("uk", "Активна"))));
        body.put("services", services);
        return body;
    }

    private static Map<String, Object> link(String serviceTypeId, boolean main) {
        Map<String, Object> link = new HashMap<>();
        link.put("serviceTypeId", serviceTypeId);
        link.put("main", main);
        return link;
    }

    private String services() {
        return "/api/v1/projects/" + project + "/services";
    }

    private Map<String, Object> serviceBody(String code, String typeId) {
        Map<String, Object> body = new HashMap<>();
        body.put("typeId", typeId);
        body.put("code", code);
        body.put("attributes", typeId.equals(holeType) ? Map.of("plannedDepth", 300) : Map.of());
        return body;
    }

    private static Map<String, Object> updateBody(Response service, LocalDate start, LocalDate end, String asset) {
        Map<String, Object> body = new HashMap<>();
        body.put("code", service.str("code"));
        body.put("attributes", service.at("attributes"));
        body.put("plannedStart", start.toString());
        body.put("plannedEnd", end.toString());
        body.put("assetId", asset);
        body.put("assigneeId", service.str("assigneeId"));
        body.put("version", service.at("version"));
        return body;
    }

    private static String id(List<?> list, String code) {
        return list.stream().<Map<?, ?>>map(t -> (Map<?, ?>) t).filter(t -> code.equals(t.get("code"))).findFirst()
                .orElseThrow().get("id").toString();
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneOffset.UTC);
    }
}
