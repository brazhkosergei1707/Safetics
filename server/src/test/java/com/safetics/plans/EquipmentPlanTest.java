package com.safetics.plans;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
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
 * План обладнання (календар): план «послуга → бурова, дати», попередження про перетин, перевірки,
 * синхронізація планових дат послуги й головної задачі, права, факт з рапортів, підстановка в нову зміну.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EquipmentPlanTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "plan-test-password";
    private static final int DURATION = 720;

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    TestApi admin;
    TestApi hr;
    TestApi driller;
    TestApi supervisor;
    TestApi client;
    String project;
    String rig;
    String freeRig;
    String holeType;
    Map<String, String> codes = new HashMap<>();

    @BeforeAll
    void setUp() {
        UUID company = addCompany("Plan Co");
        String hash = passwordEncoder.encode(PASSWORD);
        addMember(company, "+380679940001", hash, "admin");
        addMember(company, "+380679940099", hash, "head_manager");
        addMember(company, "+380679940002", hash, "worker");
        addMember(company, "+380679940003", hash, "worker");
        addMember(company, "+380679940004", hash, "client_rep");
        admin = TestApi.loggedIn(port, "+380679940001", PASSWORD);
        hr = TestApi.loggedIn(port, "+380679940099", PASSWORD);
        admin.post("/api/v1/asset-types/install-template", Map.of("templateKey", "exploration-drilling"));
        for (Object c : admin.get("/api/v1/activity-codes").list()) {
            codes.put((String) ((Map<?, ?>) c).get("code"), (String) ((Map<?, ?>) c).get("id"));
        }
        String rigType = admin.get("/api/v1/asset-types").list().stream().<Map<?, ?>>map(t -> (Map<?, ?>) t)
                .filter(t -> "drill_rig".equals(t.get("code"))).findFirst().orElseThrow().get("id").toString();
        holeType = admin.get("/api/v1/service-types").list().stream().<Map<?, ?>>map(t -> (Map<?, ?>) t)
                .filter(t -> "drill_hole".equals(t.get("code"))).findFirst().orElseThrow().get("id").toString();

        String customer = admin.post("/api/v1/customers", Map.of("name", "Plan Customer")).str("id");
        Map<String, Object> body = new HashMap<>();
        body.put("code", "PL-A");
        body.put("name", "Plan project");
        body.put("customerId", customer);
        body.put("timeZone", "UTC");
        body.put("startDate", today().minusDays(40).toString());
        body.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", DURATION)));
        project = admin.post("/api/v1/projects", body).str("id");
        admin.post("/api/v1/projects/" + project + "/activity-codes", Map.of("codeIds", List.copyOf(codes.values())));

        rig = admin.post("/api/v1/assets", Map.of("typeId", rigType, "code", "RIG-PL",
                "attributes", Map.of("model", "LF90", "engineHours", 1000))).str("id");
        freeRig = admin.post("/api/v1/assets", Map.of("typeId", rigType, "code", "RIG-FREE",
                "attributes", Map.of("model", "LF90", "engineHours", 1000))).str("id");
        admin.post("/api/v1/projects/" + project + "/equipment-assignments",
                Map.of("assetId", rig, "startDate", today().minusDays(30).toString()));

        driller = person("+380679940002", "Plan Driller", "driller");
        supervisor = person("+380679940003", "Plan Supervisor", "supervisor");
        admin.put("/api/v1/projects/" + project + "/responsibles", Map.of("supervisors",
                List.of(supervisor.get("/api/v1/auth/me").str("user.id")), "storekeepers", List.of()));
        client = TestApi.loggedIn(port, "+380679940004", PASSWORD);
    }

    @Test
    void planUpdatesServiceDatesAndWarnsOnOverlap() {
        Response bh1 = service("PL-BH1");
        Response bh2 = service("PL-BH2");
        Response bh3 = service("PL-BH3");
        LocalDate d = today().plusDays(10);

        // Перша смуга послуги — її головна задача
        Response first = admin.post(plans(), plan(rig, bh1.str("id"), d, d.plusDays(2)));
        assertThat(first.status()).isEqualTo(201);
        assertThat((List<?>) first.at("warnings")).isEmpty();
        assertThat(first.str("item.id")).isEqualTo(bh1.str("mainTaskId"));
        assertThat(first.str("item.taskTitle")).startsWith("PL-BH1 ");
        assertServiceDates(bh1, d, d.plusDays(2));
        assertTaskDates(bh1.str("mainTaskId"), d, d.plusDays(2));
        assertThat(admin.get("/api/v1/tasks/" + bh1.str("mainTaskId")).str("assetId")).isEqualTo(rig);

        Response overlap = admin.post(plans(), plan(rig, bh2.str("id"), d.plusDays(2), d.plusDays(3)));
        assertThat(overlap.status()).isEqualTo(201);
        assertThat(overlap.str("warnings[0].code")).isEqualTo("overlap");
        assertThat(overlap.str("warnings[0].serviceCode")).isEqualTo("PL-BH1");

        // Друга смуга тієї ж послуги — ні: одна головна задача на послугу, смугу переносять
        Response later = admin.post(plans(), plan(rig, bh1.str("id"), d.plusDays(5), d.plusDays(6)));
        assertThat(later.status()).isEqualTo(400);
        assertThat(later.field("serviceId")).isEqualTo("already_planned");
        assertServiceDates(bh1, d, d.plusDays(2));
        long mainTypeTasks = admin.get("/api/v1/services/" + bh1.str("id") + "/tasks").list().stream()
                .filter(t -> bh1.str("mainTaskTypeId").equals(((Map<?, ?>) t).get("typeId"))).count();
        assertThat(mainTypeTasks).isEqualTo(1);
        // Видалити смугу — головна задача лишається без обладнання, послугу можна запланувати знову
        Response bh1b = service("PL-BH1B");
        Response bar = admin.post(plans(), plan(rig, bh1b.str("id"), d.plusDays(5), d.plusDays(6)));
        assertThat(admin.delete("/api/v1/plan/" + bar.str("item.id")).status()).isEqualTo(204);
        assertThat(admin.get("/api/v1/tasks/" + bh1b.str("mainTaskId")).str("assetId")).isNull();
        assertThat(admin.post(plans(), plan(rig, bh1b.str("id"), d.plusDays(7), d.plusDays(7))).status()).isEqualTo(201);

        // Зміна смуги: версія — задачі
        Map<String, Object> moved = plan(rig, bh1.str("id"), d.plusDays(1), d.plusDays(2));
        moved.put("version", 99);
        assertThat(admin.put("/api/v1/plan/" + first.str("item.id"), moved).status()).isEqualTo(409);
        moved.put("version", admin.get("/api/v1/tasks/" + bh1.str("mainTaskId")).at("version"));
        Response updated = admin.put("/api/v1/plan/" + first.str("item.id"), moved);
        assertThat(updated.status()).isEqualTo(200);
        assertServiceDates(bh1, d.plusDays(1), d.plusDays(2));
        assertTaskDates(bh1.str("mainTaskId"), d.plusDays(1), d.plusDays(2));

        Response view = admin.get(plans() + "?from=" + d + "&to=" + d.plusDays(10));
        assertThat(view.at("canEdit")).isEqualTo(true);
        assertThat(codesOf(view, "items", "serviceCode")).containsExactly("PL-BH1", "PL-BH2", "PL-BH1B");
        assertThat(codesOf(view, "rigs", "assetCode")).containsExactly("RIG-PL");
        assertThat(codesOf(view, "unplanned", "code")).contains("PL-BH3").doesNotContain("PL-BH1", "PL-BH2", "PL-BH1B");
        assertThat(bh3.status()).isEqualTo(201);
    }

    @Test
    void taskWithEquipmentIsCalendarBar() {
        Response hole = service("PL-BH8");
        String taskId = hole.str("mainTaskId");
        LocalDate d = today().plusDays(40);
        Response task = admin.get("/api/v1/tasks/" + taskId);
        Map<String, Object> body = new HashMap<>();
        body.put("title", task.str("title"));
        body.put("assigneeId", task.str("assigneeId"));
        body.put("serviceId", hole.str("id"));
        body.put("assetId", rig);
        body.put("version", task.at("version"));
        // Обладнання без план. початку — помилка; обладнання не на проєкті — помилка
        assertThat(admin.put("/api/v1/tasks/" + taskId, body).field("plannedStart")).isEqualTo("required");
        body.put("plannedStart", d.toString());
        body.put("plannedEnd", d.plusDays(3).toString());
        body.put("assetId", freeRig);
        assertThat(admin.put("/api/v1/tasks/" + taskId, body).field("assetId")).isEqualTo("not_assigned");

        body.put("assetId", rig);
        Response saved = admin.put("/api/v1/tasks/" + taskId, body);
        assertThat(saved.status()).isEqualTo(200);
        Response view = admin.get(plans() + "?from=" + d + "&to=" + d.plusDays(6));
        Map<?, ?> item = ((List<?>) view.at("items")).stream().<Map<?, ?>>map(m -> (Map<?, ?>) m)
                .filter(m -> taskId.equals(m.get("id"))).findFirst().orElseThrow();
        assertThat(item.get("startDate")).isEqualTo(d.toString());
        assertThat(item.get("endDate")).isEqualTo(d.plusDays(3).toString());
        assertServiceDates(hole, d, d.plusDays(3));
        assertThat(admin.get("/api/v1/services/" + hole.str("id")).at("datesFromPlan")).isEqualTo(true);

        // Без обладнання — смуги немає; без дати початку задача послуги зберігається
        body.put("assetId", null);
        body.put("plannedStart", null);
        body.put("version", saved.at("version"));
        assertThat(admin.put("/api/v1/tasks/" + taskId, body).status()).isEqualTo(200);
        assertThat(codesOf(admin.get(plans() + "?from=" + d + "&to=" + d.plusDays(6)), "items", "serviceCode"))
                .doesNotContain("PL-BH8");
    }

    @Test
    void cancelledServiceStaysInCalendarAndPeopleCalendar() {
        LocalDate d = today().plusDays(60);
        Response bh = service("PL-BH9");
        assertThat(admin.post(plans(), plan(rig, bh.str("id"), d, d.plusDays(1))).status()).isEqualTo(201);
        admin.post("/api/v1/services/" + bh.str("id") + "/cancel", Map.of("reason", "Замовник відмовився"));
        Response view = admin.get(plans() + "?from=" + d + "&to=" + d.plusDays(2));
        Map<?, ?> item = ((List<?>) view.at("items")).stream().<Map<?, ?>>map(i -> (Map<?, ?>) i)
                .filter(i -> "PL-BH9".equals(i.get("serviceCode"))).findFirst().orElseThrow();
        assertThat(item.get("serviceStatus")).as("скасована послуга лишається в календарі").isEqualTo("cancelled");

        // Календар персоналу: люди проєкту, задачі за виконавцем, бригади змін
        String people = "/api/v1/projects/" + project + "/plan/people?from=" + d + "&to=" + d.plusDays(6);
        Response before = admin.get(people);
        Map<?, ?> sup = ((List<?>) before.at("people")).stream().<Map<?, ?>>map(p -> (Map<?, ?>) p)
                .filter(p -> "Plan Supervisor".equals(p.get("fullName"))).findFirst().orElseThrow();
        assertThat(((Map<?, ?>) sup.get("positionName")).values()).isNotEmpty();
        assertThat(before.at("canCreate")).isEqualTo(true);
        Map<String, Object> type = new HashMap<>();
        type.put("code", "briefing");
        type.put("name", Map.of("en", "Briefing"));
        type.put("statuses", List.of(
                Map.of("code", "new", "label", Map.of("en", "New"), "category", "new"),
                Map.of("code", "done", "label", Map.of("en", "Done"), "category", "done")));
        type.put("rules", List.of());
        Response created = admin.post("/api/v1/task-types", type);
        assertThat(created.status()).as(created.toString()).isEqualTo(201);
        String general = created.str("id");
        Map<String, Object> task = new HashMap<>();
        task.put("typeId", general);
        task.put("title", "Інструктаж бригади");
        task.put("assigneeId", sup.get("userId"));
        task.put("plannedStart", d.plusDays(1).toString());
        task.put("plannedEnd", d.plusDays(3).toString());
        task.put("attributes", Map.of());
        String taskId = admin.post("/api/v1/projects/" + project + "/tasks", task).str("id");
        Response after = driller.get(people);
        assertThat(after.status()).as("бурильник бачить усю бригаду").isEqualTo(200);
        assertThat(((List<?>) after.at("people")).size()).isGreaterThanOrEqualTo(2);
        Map<?, ?> own = ((List<?>) after.at("tasks")).stream().<Map<?, ?>>map(t -> (Map<?, ?>) t)
                .filter(t -> taskId.equals(t.get("id"))).findFirst().orElseThrow();
        assertThat(own.get("personnelId")).isEqualTo(sup.get("personnelId"));
        assertThat(own.get("shiftTask")).isEqualTo(false);
        assertThat(own.get("overdue")).isEqualTo(false);
        assertThat(after.at("canCreate")).isEqualTo(false);
        assertThat(client.get(people).status()).as("портал календаря не бачить").isIn(403, 404);
    }

    @Test
    void validation() {
        String hole = service("PL-BH4").str("id");
        LocalDate d = today().plusDays(20);
        assertThat(admin.post(plans(), plan(freeRig, hole, d, d)).field("assetId")).isEqualTo("not_assigned");
        assertThat(admin.post(plans(), plan(rig, hole, d, d.minusDays(1))).field("endDate")).isEqualTo("before_start");
        assertThat(admin.post(plans(), plan(rig, hole, today().minusDays(50), d)).field("startDate"))
                .isEqualTo("outside_project");
        assertThat(admin.post(plans(), plan(rig, UUID.randomUUID().toString(), d, d)).field("serviceId"))
                .isEqualTo("not_found");
        assertThat(admin.get(plans() + "?from=" + d + "&to=" + d.plusDays(200)).field("to")).isEqualTo("too_long");
    }

    @Test
    void rights() {
        String hole = service("PL-BH5").str("id");
        LocalDate d = today().plusDays(30);
        Response view = driller.get(plans() + "?from=" + d + "&to=" + d.plusDays(6));
        assertThat(view.status()).isEqualTo(200);
        assertThat(view.at("canEdit")).isEqualTo(false);
        assertThat(driller.post(plans(), plan(rig, hole, d, d)).status()).isEqualTo(403);
        assertThat(supervisor.get(plans() + "?from=" + d + "&to=" + d.plusDays(6)).at("canEdit")).isEqualTo(true);
        assertThat(supervisor.post(plans(), plan(rig, hole, d, d)).status()).isEqualTo(201);
        assertThat(client.get(plans() + "?from=" + d + "&to=" + d.plusDays(6)).status()).isIn(403, 404);
    }

    @Test
    void factFromReportsAndPrefillFromPlan() {
        Response bh6 = service("PL-BH6");
        Response bh7 = service("PL-BH7");
        LocalDate first = today().minusDays(4);
        String shiftId = shift(first);
        Map<String, Object> row = new HashMap<>();
        row.put("startMinute", 0);
        row.put("endMinute", DURATION);
        row.put("activityCodeId", codes.get("DRL"));
        row.put("taskId", bh6.str("mainTaskId"));
        row.put("interval", Map.of("depthFrom", 0, "depthTo", 20, "coreSize", "HQ", "coreLength", 19));
        Map<String, Object> body = new HashMap<>();
        body.put("times", List.of(row));
        body.put("quantities", List.of());
        body.put("consumables", List.of());
        body.put("meters", List.of());
        body.put("version", 0);
        assertThat(admin.put("/api/v1/shifts/" + shiftId + "/report", body).status()).isEqualTo(200);

        Response view = admin.get(plans() + "?from=" + first.minusDays(1) + "&to=" + first.plusDays(1));
        Map<?, ?> fact = (Map<?, ?>) ((List<?>) view.at("facts")).getFirst();
        assertThat(fact.get("serviceCode")).isEqualTo("PL-BH6");
        assertThat(fact.get("date")).isEqualTo(first.toString());
        assertThat(((Number) fact.get("minutes")).intValue()).isEqualTo(DURATION);
        assertThat(new BigDecimal(fact.get("meters").toString())).isEqualByComparingTo("20");

        // План на наступний день — PL-BH7: у новому рапорті вона перша, далі PL-BH6 з попередньої зміни
        LocalDate next = first.plusDays(1);
        admin.post(plans(), plan(rig, bh7.str("id"), next, next));
        List<?> prefill = (List<?>) admin.get("/api/v1/shifts/" + shift(next) + "/report").at("prefill");
        assertThat(prefill).hasSize(2);
        assertThat(((Map<?, ?>) prefill.get(0)).get("serviceCode")).isEqualTo("PL-BH7");
        assertThat(((Map<?, ?>) prefill.get(0)).get("taskId")).isEqualTo(bh7.str("mainTaskId"));
        assertThat(((Map<?, ?>) prefill.get(1)).get("serviceCode")).isEqualTo("PL-BH6");
        assertThat(new BigDecimal(((Map<?, ?>) prefill.get(1)).get("depthFrom").toString())).isEqualByComparingTo("20");
    }

    private void assertServiceDates(Response service, LocalDate start, LocalDate end) {
        Response saved = admin.get("/api/v1/services/" + service.str("id"));
        assertThat(saved.str("plannedStart")).isEqualTo(start.toString());
        assertThat(saved.str("plannedEnd")).isEqualTo(end.toString());
    }

    private void assertTaskDates(String taskId, LocalDate start, LocalDate end) {
        Response task = admin.get("/api/v1/tasks/" + taskId);
        assertThat(task.str("plannedStart")).isEqualTo(start.toString());
        assertThat(task.str("plannedEnd")).isEqualTo(end.toString());
    }

    private static List<Object> codesOf(Response view, String list, String key) {
        return ((List<?>) view.at(list)).stream().<Map<?, ?>>map(m -> (Map<?, ?>) m).map(m -> (Object) m.get(key)).toList();
    }

    private TestApi person(String phone, String name, String positionCode) {
        String position = admin.get("/api/v1/positions").list().stream().<Map<?, ?>>map(p -> (Map<?, ?>) p)
                .filter(p -> positionCode.equals(p.get("code"))).findFirst().orElseThrow().get("id").toString();
        Map<String, Object> person = new HashMap<>();
        person.put("fullName", name);
        person.put("phone", phone);
        person.put("positionId", position);
        String id = hr.post("/api/v1/personnel", person).str("id");
        hr.post("/api/v1/personnel/" + id + "/login", Map.of());
        admin.post("/api/v1/projects/" + project + "/personnel-assignments",
                Map.of("personnelId", id, "startDate", today().minusDays(30).toString()));
        return TestApi.loggedIn(port, phone, PASSWORD);
    }

    private Response service(String code) {
        Response service = admin.post("/api/v1/projects/" + project + "/services", Map.of("typeId", holeType, "code", code,
                "attributes", Map.of("plannedDepth", 300)));
        assertThat(service.status()).isEqualTo(201);
        return service;
    }

    private String shift(LocalDate date) {
        Response shift = admin.post("/api/v1/projects/" + project + "/shifts",
                Map.of("assetId", rig, "date", date.toString(), "shiftCode", "day"));
        assertThat(shift.status()).isEqualTo(201);
        return shift.str("id");
    }

    private String plans() {
        return "/api/v1/projects/" + project + "/plan";
    }

    private static Map<String, Object> plan(String asset, String service, LocalDate start, LocalDate end) {
        Map<String, Object> plan = new HashMap<>();
        plan.put("assetId", asset);
        plan.put("serviceId", service);
        plan.put("startDate", start.toString());
        plan.put("endDate", end.toString());
        return plan;
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneOffset.UTC);
    }
}
