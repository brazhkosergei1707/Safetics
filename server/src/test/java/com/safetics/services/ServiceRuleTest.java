package com.safetics.services;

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
 * Правило «Створити послугу» (огляд свердловини → буріння), тип задачі, що керує статусом послуги, — з типом
 * послуги (1 : 1), такі задачі — лише головні; видалення зміни.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ServiceRuleTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "rule-test-password";

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    TestApi admin;
    String project;
    String holeType;
    String inspectionType;
    String inspectionTaskType;

    @BeforeAll
    void setUp() {
        UUID company = addCompany("Rules Co");
        addMember(company, "+380679890001", passwordEncoder.encode(PASSWORD), "admin");
        admin = TestApi.loggedIn(port, "+380679890001", PASSWORD);
        admin.post("/api/v1/asset-types/install-template", Map.of("templateKey", "exploration-drilling"));
        holeType = id(admin.get("/api/v1/service-types").list(), "drill_hole");
        Response inspection = admin.post("/api/v1/service-types", Map.of("code", "well_inspection",
                "name", Map.of("uk", "Огляд свердловини"), "fields", List.of()));
        inspectionType = inspection.str("id");
        inspectionTaskType = inspection.str("taskTypeId");

        Map<String, Object> body = new HashMap<>();
        body.put("code", "RU-A");
        body.put("name", "Rules project");
        body.put("customerId", admin.post("/api/v1/customers", Map.of("name", "Rules Customer")).str("id"));
        body.put("timeZone", "UTC");
        body.put("startDate", LocalDate.now(ZoneOffset.UTC).minusDays(30).toString());
        body.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", 720)));
        project = admin.post("/api/v1/projects", body).str("id");
    }

    @Test
    void doneInspectionCreatesDrillingService() {
        Map<String, Object> type = typeBody(inspectionTaskType);
        Map<String, Object> rule = new HashMap<>(Map.of("trigger", "status_category", "category", "done",
                "action", "create_service"));
        type.put("rules", List.of(rule));
        assertThat(admin.put("/api/v1/task-types/" + inspectionTaskType, type).field("rules[0].serviceType")).isEqualTo("required");
        rule.put("serviceType", "drill_hole");
        rule.put("codeSuffix", "-B C");
        assertThat(admin.put("/api/v1/task-types/" + inspectionTaskType, type).field("rules[0].codeSuffix"))
                .isEqualTo("invalid_format");
        rule.put("codeSuffix", "-B");
        assertThat(admin.put("/api/v1/task-types/" + inspectionTaskType, type).status()).isEqualTo(200);

        // Код WELL-12-B уже зайнятий — нова послуга отримає номер
        admin.post(services(), Map.of("typeId", holeType, "code", "WELL-12-B", "attributes", Map.of("plannedDepth", 50)));
        Response inspection = admin.post(services(), Map.of("typeId", inspectionType, "code", "WELL-12", "attributes", Map.of()));
        String task = inspection.str("mainTaskId");
        int version = ((Number) admin.get("/api/v1/tasks/" + task).at("version")).intValue();
        admin.post("/api/v1/tasks/" + task + "/status", Map.of("status", "in_progress", "version", version));
        Response done = admin.post("/api/v1/tasks/" + task + "/status", Map.of("status", "done", "version", version + 1));
        assertThat(done.str("statusCategory")).isEqualTo("done");

        Map<?, ?> drilling = admin.get(services()).list().stream().<Map<?, ?>>map(s -> (Map<?, ?>) s)
                .filter(s -> "WELL-12-B2".equals(s.get("code"))).findFirst().orElseThrow();
        assertThat(drilling.get("typeId")).isEqualTo(holeType);
        assertThat(drilling.get("mainTaskId")).as("головна задача — як зазвичай").isNotNull();
        assertThat(admin.get("/api/v1/tasks/" + task + "/links").toString()).contains(drilling.get("mainTaskId").toString());
        assertThat(admin.get("/api/v1/tasks/" + task + "/history").list().toString()).contains("WELL-12-B2");
    }

    @Test
    void serviceTaskTypeNeedsServiceTypeOneToOne() {
        Map<String, Object> body = new HashMap<>();
        body.put("code", "survey_task");
        body.put("name", Map.of("uk", "Обстеження"));
        body.put("statuses", List.of(
                Map.of("code", "new", "label", Map.of("uk", "Нова"), "category", "new"),
                Map.of("code", "done", "label", Map.of("uk", "Готово"), "category", "done"),
                Map.of("code", "cancelled", "label", Map.of("uk", "Скасовано"), "category", "cancelled")));
        body.put("subjectKind", "service");
        body.put("syncService", true);
        assertThat(admin.post("/api/v1/task-types", body).field("serviceTypeId")).isEqualTo("required");

        Response survey = admin.post("/api/v1/service-types", Map.of("code", "survey", "name", Map.of("uk", "Обстеження"),
                "fields", List.of()));
        body.put("serviceTypeId", survey.str("id"));
        Response created = admin.post("/api/v1/task-types", body);
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.str("serviceTypeId")).isEqualTo(survey.str("id"));
        assertThat(admin.get("/api/v1/service-types").list().stream().<Map<?, ?>>map(s -> (Map<?, ?>) s)
                .filter(s -> "survey".equals(s.get("code"))).findFirst().orElseThrow().get("taskTypeId"))
                .isEqualTo(created.str("id"));

        // Тип послуги не змінюється; той самий тип задачі для іншого типу послуги — ні
        Map<String, Object> other = new HashMap<>(body);
        other.put("serviceTypeId", inspectionType);
        assertThat(admin.put("/api/v1/task-types/" + created.str("id"), other).field("serviceTypeId")).isEqualTo("immutable");
        assertThat(admin.post("/api/v1/service-types", Map.of("code", "survey_two", "name", Map.of("uk", "Інше"),
                "fields", List.of(), "taskTypeId", created.str("id"))).field("taskTypeId")).isEqualTo("in_use");
    }

    @Test
    void archivingServiceTypeArchivesItsMainTaskType() {
        Response type = admin.post("/api/v1/service-types", Map.of("code", "well_logging", "name", Map.of("uk", "Каротаж"),
                "fields", List.of()));
        assertThat(type.status()).isEqualTo(201);
        String taskType = type.str("taskTypeId");
        // Тип головної задачі активного типу послуги окремо в архів не йде
        assertThat(admin.post("/api/v1/task-types/" + taskType + "/archive", Map.of()).status()).isEqualTo(409);
        assertThat(archived(taskType)).isFalse();

        assertThat(admin.post("/api/v1/service-types/" + type.str("id") + "/archive", Map.of()).status()).isEqualTo(200);
        assertThat(archived(taskType)).as("архів типу послуги архівує тип головної задачі").isTrue();
        assertThat(admin.post("/api/v1/service-types/" + type.str("id") + "/restore", Map.of()).status()).isEqualTo(200);
        assertThat(archived(taskType)).as("відновлення — разом").isFalse();
    }

    private boolean archived(String taskTypeId) {
        return Boolean.TRUE.equals(admin.get("/api/v1/task-types?includeArchived=true").list().stream()
                .<Map<?, ?>>map(t -> (Map<?, ?>) t).filter(t -> taskTypeId.equals(t.get("id"))).findFirst().orElseThrow()
                .get("archived"));
    }

    @Test
    void taskWithoutServiceCreatesServiceAndCarriesCustomer() {
        // Тип задачі без предмета, із «Замовник у задачі» і правилом «Створити послугу» (поле deep → plannedDepth немає)
        Map<String, Object> type = new HashMap<>();
        type.put("code", "site_visit");
        type.put("name", Map.of("uk", "Огляд скважини"));
        type.put("statuses", List.of(
                Map.of("code", "new", "label", Map.of("uk", "Нова"), "category", "new"),
                Map.of("code", "done", "label", Map.of("uk", "Виконано"), "category", "done")));
        type.put("fields", List.of(Map.of("key", "plannedDepth", "type", "number", "label", Map.of("uk", "Глибина"),
                "required", false)));
        type.put("hasCustomer", true);
        type.put("rules", List.of(Map.of("trigger", "status_category", "category", "done", "action", "create_service",
                "serviceType", "drill_hole", "codeSuffix", "_drill")));
        Response created = admin.post("/api/v1/task-types", type);
        assertThat(created.status()).as(created.toString()).isEqualTo(201);
        assertThat(created.at("hasCustomer")).isEqualTo(true);
        String typeId = created.str("id");

        // Проєкт із замовником: замовник задачі — замовник проєкту; послуга — з лічильника
        Response visit = admin.post("/api/v1/projects/" + project + "/tasks", Map.of("typeId", typeId, "title", "Огляд",
                "plannedStart", LocalDate.now(ZoneOffset.UTC).toString(), "attributes", Map.of("plannedDepth", 120)));
        assertThat(visit.status()).as(visit.toString()).isEqualTo(201);
        assertThat(visit.str("customerName")).isEqualTo("Rules Customer");
        done(visit);
        Map<?, ?> drilling = admin.get(services()).list().stream().<Map<?, ?>>map(x -> (Map<?, ?>) x)
                .filter(x -> String.valueOf(x.get("code")).startsWith("DH-"))
                .findFirst().orElseThrow();
        assertThat(((Map<?, ?>) drilling.get("attributes")).get("plannedDepth").toString()).as("поле з тим самим ключем").isEqualTo("120");
        assertThat(admin.get("/api/v1/tasks/" + visit.str("id") + "/links").toString())
                .contains(drilling.get("mainTaskId").toString());

        // Постійний проєкт без замовника: замовник задачі обов'язковий, «новий за назвою» — можна
        Map<String, Object> body = new HashMap<>();
        body.put("code", "RU-P");
        body.put("name", "Permanent");
        body.put("timeZone", "UTC");
        body.put("startDate", LocalDate.now(ZoneOffset.UTC).minusDays(30).toString());
        body.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", 720)));
        String permanent = admin.post("/api/v1/projects", body).str("id");
        Map<String, Object> task = new HashMap<>(Map.of("typeId", typeId, "title", "Виїзд",
                "plannedStart", LocalDate.now(ZoneOffset.UTC).toString()));
        assertThat(admin.post("/api/v1/projects/" + permanent + "/tasks", task).field("customerId")).isEqualTo("required");
        task.put("newCustomerName", "Фермер Петренко");
        Response trip = admin.post("/api/v1/projects/" + permanent + "/tasks", task);
        assertThat(trip.status()).as(trip.toString()).isEqualTo(201);
        assertThat(trip.str("customerName")).isEqualTo("Фермер Петренко");
        done(trip);
        Map<?, ?> water = admin.get("/api/v1/projects/" + permanent + "/services").list().stream()
                .<Map<?, ?>>map(x -> (Map<?, ?>) x).findFirst().orElseThrow();
        assertThat(water.get("code")).isEqualTo("DH-001");
        assertThat(water.get("customerId")).as("замовник нової послуги — із задачі").isEqualTo(trip.str("customerId"));
        // Картка замовника: задача з ним
        assertThat(admin.get("/api/v1/customers/" + trip.str("customerId") + "/tasks").list().toString())
                .contains(trip.str("id"));

        // Тип без «Замовник у задачі» в постійному проєкті: правило пропускається з причиною
        type.put("code", "site_visit_plain");
        type.put("hasCustomer", false);
        String plainType = admin.post("/api/v1/task-types", type).str("id");
        Response plain = admin.post("/api/v1/projects/" + permanent + "/tasks", Map.of("typeId", plainType, "title", "Без замовника",
                "plannedStart", LocalDate.now(ZoneOffset.UTC).toString()));
        assertThat(plain.str("customerId")).isNull();
        done(plain);
        assertThat(admin.get("/api/v1/tasks/" + plain.str("id") + "/history").list().toString()).contains("no_customer");
    }

    @Test
    void serviceNumberFromTypePrefixAndDefaultTitles() {
        assertThat(admin.post("/api/v1/service-types", Map.of("code", "pump_bad", "name", Map.of("uk", "Насос"),
                "fields", List.of(), "numberPrefix", "a b")).field("numberPrefix")).isEqualTo("invalid_format");
        Response type = admin.post("/api/v1/service-types", Map.of("code", "pump_mount", "name", Map.of("uk", "Монтаж насоса"),
                "fields", List.of(), "numberPrefix", "pmp"));
        assertThat(type.str("numberPrefix")).isEqualTo("PMP");
        // Без префікса — з коду: кілька слів — перші літери
        assertThat(admin.post("/api/v1/service-types", Map.of("code", "well_pump_check", "name", Map.of("uk", "Перевірка"),
                "fields", List.of())).str("numberPrefix")).isEqualTo("WPC");

        Response first = admin.post(services(), Map.of("typeId", type.str("id"), "attributes", Map.of()));
        assertThat(first.status()).as(first.toString()).isEqualTo(201);
        assertThat(first.str("code")).isEqualTo("PMP-001");
        assertThat(first.str("name")).as("назва за замовчуванням — номер").isEqualTo("PMP-001");
        Response named = admin.post(services(), Map.of("typeId", type.str("id"), "name", "Насос на фермі", "attributes", Map.of()));
        assertThat(named.str("code")).isEqualTo("PMP-002");
        assertThat(named.str("name")).isEqualTo("Насос на фермі");
        // Зайнятий номер пропускається
        admin.post(services(), Map.of("typeId", type.str("id"), "code", "PMP-004", "attributes", Map.of()));
        assertThat(admin.post(services(), Map.of("typeId", type.str("id"), "attributes", Map.of())).str("code")).isEqualTo("PMP-005");

        // Задача без назви — «назва типу + номер задачі»
        Map<String, Object> taskType = new HashMap<>();
        taskType.put("code", "callback");
        taskType.put("name", Map.of("uk", "Дзвінок клієнту"));
        taskType.put("statuses", List.of(Map.of("code", "new", "label", Map.of("uk", "Нова"), "category", "new"),
                Map.of("code", "done", "label", Map.of("uk", "Виконано"), "category", "done")));
        String typeId = admin.post("/api/v1/task-types", taskType).str("id");
        Response task = admin.post("/api/v1/projects/" + project + "/tasks", Map.of("typeId", typeId,
                "plannedStart", LocalDate.now(ZoneOffset.UTC).toString()));
        assertThat(task.status()).as(task.toString()).isEqualTo(201);
        assertThat(task.str("title")).isEqualTo("Дзвінок клієнту " + task.at("number"));
    }

    @Test
    void mainTaskCustomerFollowsService() {
        // Тип послуги, тип головної задачі — із «Замовник у задачі»
        Response serviceType = admin.post("/api/v1/service-types", Map.of("code", "pump_fix", "name", Map.of("uk", "Ремонт насоса"),
                "fields", List.of()));
        String taskTypeId = serviceType.str("taskTypeId");
        Map<?, ?> view = admin.get("/api/v1/task-types").list().stream().<Map<?, ?>>map(x -> (Map<?, ?>) x)
                .filter(x -> taskTypeId.equals(x.get("id"))).findFirst().orElseThrow();
        Map<String, Object> request = new HashMap<>();
        for (String key : List.of("code", "name", "statuses", "fields", "closingFields", "subjectKind", "syncService",
                "childrenBlockClose", "rules", "autoCreate", "requiresApproval", "serviceTypeId")) {
            request.put(key, view.get(key));
        }
        request.put("hasCustomer", true);
        Response updatedType = admin.put("/api/v1/task-types/" + taskTypeId, request);
        assertThat(updatedType.status()).as(updatedType.toString()).isEqualTo(200);

        Map<String, Object> body = new HashMap<>();
        body.put("code", "RU-M");
        body.put("name", "Permanent main");
        body.put("timeZone", "UTC");
        body.put("startDate", LocalDate.now(ZoneOffset.UTC).minusDays(30).toString());
        body.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", 720)));
        String permanent = admin.post("/api/v1/projects", body).str("id");
        String first = admin.post("/api/v1/customers", Map.of("name", "Ферма Перша")).str("id");
        String second = admin.post("/api/v1/customers", Map.of("name", "Ферма Друга")).str("id");

        Response service = admin.post("/api/v1/projects/" + permanent + "/services",
                Map.of("typeId", serviceType.str("id"), "customerId", first, "attributes", Map.of()));
        assertThat(service.status()).as(service.toString()).isEqualTo(201);
        String mainTask = service.str("mainTaskId");
        assertThat(admin.get("/api/v1/tasks/" + mainTask).str("customerId")).as("замовник нової послуги").isEqualTo(first);

        // Новий замовник послуги — і в головній задачі
        Map<String, Object> update = new HashMap<>();
        update.put("code", service.str("code"));
        update.put("name", service.str("name"));
        update.put("customerId", second);
        update.put("attributes", Map.of());
        update.put("version", service.at("version"));
        Response changed = admin.put("/api/v1/services/" + service.str("id"), update);
        assertThat(changed.status()).as(changed.toString()).isEqualTo(200);
        Response task = admin.get("/api/v1/tasks/" + mainTask);
        assertThat(task.str("customerId")).isEqualTo(second);
        assertThat(task.str("customerName")).isEqualTo("Ферма Друга");

        // Окремо в задачі не змінюється
        Map<String, Object> taskUpdate = new HashMap<>();
        taskUpdate.put("title", task.str("title"));
        taskUpdate.put("serviceId", service.str("id"));
        taskUpdate.put("plannedStart", task.str("plannedStart"));
        taskUpdate.put("version", task.at("version"));
        taskUpdate.put("customerId", first);
        assertThat(admin.put("/api/v1/tasks/" + mainTask, taskUpdate).field("customerId")).isEqualTo("from_service");
    }

    private void done(Response task) {
        int version = ((Number) admin.get("/api/v1/tasks/" + task.str("id")).at("version")).intValue();
        Response moved = admin.post("/api/v1/tasks/" + task.str("id") + "/status", Map.of("status", "done", "version", version));
        assertThat(moved.str("statusCategory")).as(moved.toString()).isEqualTo("done");
    }

    // ---------------------------------------------------------------- допоміжне

    private Map<String, Object> typeBody(String taskTypeId) {
        Map<?, ?> type = admin.get("/api/v1/task-types").list().stream().<Map<?, ?>>map(t -> (Map<?, ?>) t)
                .filter(t -> taskTypeId.equals(t.get("id"))).findFirst().orElseThrow();
        Map<String, Object> body = new HashMap<>();
        for (String key : List.of("code", "name", "statuses", "fields", "closingFields", "subjectKind", "syncService",
                "childrenBlockClose", "rules", "autoCreate", "requiresApproval", "serviceTypeId")) {
            body.put(key, type.get(key));
        }
        return body;
    }

    private String services() {
        return "/api/v1/projects/" + project + "/services";
    }

    private static String id(List<?> list, String code) {
        return list.stream().<Map<?, ?>>map(t -> (Map<?, ?>) t).filter(t -> code.equals(t.get("code"))).findFirst()
                .orElseThrow().get("id").toString();
    }
}
