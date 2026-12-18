package com.safetics.shifts;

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
 * Змінний рапорт: чернетка → подання (після чек-листа), перевірки журналу часу, попередження,
 * заповнення з попередньої зміни, мотогодини в обладнання, права; зміни за період.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ShiftReportTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "report-test-password";
    /** Одна 12-годинна зміна 06:00 */
    private static final int DURATION = 720;

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    TestApi admin;
    /** Виконавців заводить головний менеджер (адмін не має personnel.manage) */
    TestApi hr;
    TestApi driller;
    TestApi other;
    String project;
    String rig;
    String hole;
    String holeTask;
    String drillerPerson;
    Map<String, String> codes = new HashMap<>();
    Map<String, String> items = new HashMap<>();

    @BeforeAll
    void setUp() {
        UUID company = addCompany("Reports Co");
        String hash = passwordEncoder.encode(PASSWORD);
        addMember(company, "+380679900001", hash, "admin");
        addMember(company, "+380679900099", hash, "head_manager");
        addMember(company, "+380679900002", hash, "worker");
        UUID otherId = addMember(company, "+380679900003", hash, "worker");
        admin = TestApi.loggedIn(port, "+380679900001", PASSWORD);
        hr = TestApi.loggedIn(port, "+380679900099", PASSWORD);
        admin.post("/api/v1/asset-types/install-template", Map.of("templateKey", "exploration-drilling"));
        for (Object c : admin.get("/api/v1/activity-codes").list()) {
            codes.put((String) ((Map<?, ?>) c).get("code"), (String) ((Map<?, ?>) c).get("id"));
        }
        for (Object i : admin.get("/api/v1/consumable-items").list()) {
            items.put((String) ((Map<?, ?>) i).get("code"), (String) ((Map<?, ?>) i).get("id"));
        }
        String rigType = admin.get("/api/v1/asset-types").list().stream().<Map<?, ?>>map(t -> (Map<?, ?>) t)
                .filter(t -> "drill_rig".equals(t.get("code"))).findFirst().orElseThrow().get("id").toString();
        String holeType = admin.get("/api/v1/service-types").list().stream().<Map<?, ?>>map(t -> (Map<?, ?>) t)
                .filter(t -> "drill_hole".equals(t.get("code"))).findFirst().orElseThrow().get("id").toString();
        String position = admin.get("/api/v1/positions").list().stream().<Map<?, ?>>map(p -> (Map<?, ?>) p)
                .filter(p -> "driller".equals(p.get("code"))).findFirst().orElseThrow().get("id").toString();

        String customer = admin.post("/api/v1/customers", Map.of("name", "Reports Customer")).str("id");
        Map<String, Object> body = new HashMap<>();
        body.put("code", "RP-A");
        body.put("name", "Reports project");
        body.put("customerId", customer);
        body.put("timeZone", "UTC");
        body.put("startDate", today().minusDays(40).toString());
        body.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", DURATION)));
        project = admin.post("/api/v1/projects", body).str("id");
        // Новий проєкт — без кодів операцій: додаємо всі коди компанії
        admin.post("/api/v1/projects/" + project + "/activity-codes", Map.of("codeIds", List.copyOf(codes.values())));
        admin.post("/api/v1/projects/" + project + "/access", Map.of("userId", otherId.toString()));

        rig = admin.post("/api/v1/assets", Map.of("typeId", rigType, "code", "RIG-RP",
                "attributes", Map.of("model", "LF90", "engineHours", 1000))).str("id");
        admin.post("/api/v1/projects/" + project + "/equipment-assignments",
                Map.of("assetId", rig, "startDate", today().minusDays(30).toString()));

        Response service = admin.post("/api/v1/projects/" + project + "/services", Map.of("typeId", holeType, "code", "RP-BH1",
                "attributes", Map.of("plannedDepth", 300)));
        hole = service.str("id");
        holeTask = service.str("mainTaskId");

        Map<String, Object> person = new HashMap<>();
        person.put("fullName", "Report Driller");
        person.put("phone", "+380679900002");
        person.put("positionId", position);
        drillerPerson = hr.post("/api/v1/personnel", person).str("id");
        hr.post("/api/v1/personnel/" + drillerPerson + "/login", Map.of());
        admin.post("/api/v1/projects/" + project + "/personnel-assignments",
                Map.of("personnelId", drillerPerson, "startDate", today().minusDays(30).toString()));
        driller = TestApi.loggedIn(port, "+380679900002", PASSWORD);
        other = TestApi.loggedIn(port, "+380679900003", PASSWORD);
    }

    @Test
    void draftSubmitAndChecks() {
        Response shift = shift(today().minusDays(8));
        String shiftId = shift.str("id");
        Response empty = admin.get(report(shiftId));
        assertThat(empty.str("status")).isEqualTo("new");
        assertThat(empty.at("canEdit")).isEqualTo(true);

        Map<String, Object> body = body(List.of(time(0, 600, "DRL", holeTask), time(600, DURATION, "MAINT", null)),
                List.of(interval(0, 35.5, 34)), 0);
        Response draft = admin.put(report(shiftId), body);
        assertThat(draft.status()).isEqualTo(200);
        assertThat(draft.str("status")).isEqualTo("draft");
        assertThat(draft.at("totals.billableMinutes")).isEqualTo(600);
        assertThat(draft.at("totals.nonBillableMinutes")).isEqualTo(120);
        assertThat(draft.str("totals.meters")).isEqualTo("35.5");
        assertThat(draft.str("totals.recovery")).isEqualTo("95.8");
        assertThat((List<?>) draft.at("errors")).isEmpty();
        assertThat((List<?>) draft.at("warnings")).isEmpty();
        String reportTask = draft.str("reportTaskId");
        assertThat(admin.get("/api/v1/tasks/" + reportTask).str("statusCategory")).as("блокує чек-лист").isEqualTo("new");
        assertThat(admin.get("/api/v1/assets/" + rig).str("attributes.engineHours")).as("кінець — в обладнання вже при збереженні")
                .isEqualTo("1012.0");

        int version = ((Number) draft.at("version")).intValue();
        assertThat(admin.post(report(shiftId) + "/submit", Map.of("version", version)).str("error"))
                .isEqualTo("checklist_required");
        closeChecklist(shiftId);
        Response submitted = admin.post(report(shiftId) + "/submit", Map.of("version", version));
        assertThat(submitted.str("status")).isEqualTo("submitted");
        assertThat(admin.get("/api/v1/tasks/" + reportTask).str("status")).isEqualTo("submitted");
        assertThat(admin.get("/api/v1/assets/" + rig).str("attributes.engineHours")).as("мотогодини в обладнання")
                .isEqualTo("1012.0");

        Map<String, Object> again = body(List.of(time(0, DURATION, "MAINT", null)), List.of(), submitted.at("version"));
        assertThat(admin.put(report(shiftId), again).str("error")).isEqualTo("report_submitted");
        assertThat(admin.put("/api/v1/shifts/" + shiftId + "/crew", Map.of("version", shift.at("version"), "crew", List.of()))
                .str("error")).isEqualTo("report_submitted");
        Response reopened = admin.post(report(shiftId) + "/reopen", Map.of("version", submitted.at("version")));
        assertThat(reopened.str("status")).isEqualTo("draft");
        assertThat(admin.get("/api/v1/tasks/" + reportTask).str("status")).isEqualTo("draft");

        // Наступна зміна: заповнення з попередньої, перевірки журналу, попередження
        String next = shift(today().minusDays(7)).str("id");
        Response fresh = admin.get(report(next));
        List<?> prefill = (List<?>) fresh.at("prefill");
        assertThat(prefill).hasSize(1);
        assertThat(((Map<?, ?>) prefill.getFirst()).get("depthFrom").toString()).isEqualTo("35.5");
        assertThat(((Map<?, ?>) prefill.getFirst()).get("taskId")).as("задача буріння з попередньої зміни").isEqualTo(holeTask);
        Map<?, ?> meter = (Map<?, ?>) ((List<?>) fresh.at("meters")).getFirst();
        assertThat(meter.get("startValue").toString()).isEqualTo("1012.0");

        Map<String, Object> gappy = body(List.of(time(0, 300, "DRL", holeTask), time(400, DURATION, "DRL", holeTask)),
                List.of(interval(40, 50, 12)), 0);
        Response saved = admin.put(report(next), gappy);
        assertThat(((List<?>) saved.at("errors")).stream().<Map<?, ?>>map(e -> (Map<?, ?>) e).map(e -> (Object) e.get("code")))
                .contains("time_gap", "time_total");
        assertThat(((List<?>) saved.at("warnings")).stream().<Map<?, ?>>map(e -> (Map<?, ?>) e).map(e -> (Object) e.get("code")))
                .contains("depth_gap", "core_over_100");
        closeChecklist(next);
        assertThat(admin.post(report(next) + "/submit", Map.of("version", saved.at("version"))).str("error"))
                .isEqualTo("report_incomplete");
    }

    @Test
    void validationAndRights() {
        String shiftId = shift(today().minusDays(5)).str("id");
        Map<String, Object> outside = body(List.of(time(0, DURATION + 60, "DRL", null)), List.of(), 0);
        assertThat(admin.put(report(shiftId), outside).field("times[0].endMinute")).isEqualTo("outside_shift");
        Map<String, Object> quantity = body(List.of(), List.of(), 0);
        quantity.put("quantities", List.of(Map.of("serviceId", hole, "quantity", 10)));
        assertThat(admin.put(report(shiftId), quantity).field("quantities[0].serviceId")).isEqualTo("use_intervals");

        Map<String, Object> ok = body(List.of(time(0, DURATION, "MAINT", null)), List.of(), 0);
        assertThat(other.put(report(shiftId), ok).status()).as("не в бригаді — зміни не видно").isEqualTo(404);
        // Бурильник зміни заповнює свій рапорт
        Response shift = admin.get("/api/v1/shifts/" + shiftId);
        admin.put("/api/v1/shifts/" + shiftId + "/crew", Map.of("version", shift.at("version"),
                "crew", List.of(Map.of("personnelId", drillerPerson, "lead", true))));
        assertThat(driller.put(report(shiftId), ok).status()).isEqualTo(200);
    }

    @Test
    void drillingRowCarriesInterval() {
        String shiftId = shift(today().minusDays(3)).str("id");
        // Буріння без задачі — помилка; задача не про свердловину — помилка; інтервал на не-бурінні — помилка
        Map<String, Object> noTask = body(List.of(time(0, DURATION, "DRL", null)), List.of(), 0);
        assertThat(admin.put(report(shiftId), noTask).field("times[0].taskId")).isEqualTo("required");
        String reportTask = (String) ((List<?>) admin.get("/api/v1/shifts/" + shiftId).at("tasks")).stream()
                .<Map<?, ?>>map(t -> (Map<?, ?>) t).filter(t -> "shift_report".equals(t.get("typeCode")))
                .findFirst().orElseThrow().get("id");
        Map<String, Object> notHole = body(List.of(time(0, DURATION, "DRL", reportTask)), List.of(), 0);
        assertThat(admin.put(report(shiftId), notHole).field("times[0].taskId")).isEqualTo("no_service");
        Map<String, Object> maint = time(0, DURATION, "MAINT", null);
        maint.put("interval", interval(0, 5, 5));
        Map<String, Object> wrongCode = body(List.of(maint), List.of(), 0);
        assertThat(admin.put(report(shiftId), wrongCode).field("times[0].interval")).isEqualTo("not_drilling");
        Map<String, Object> reversed = body(List.of(time(0, DURATION, "DRL", holeTask)), List.of(interval(10, 5, 5)), 0);
        assertThat(admin.put(report(shiftId), reversed).field("times[0].interval.depthTo")).isEqualTo("before_from");

        // Рядок буріння з інтервалом: свердловина — із задачі; другий рядок без інтервалу — попередження
        Map<String, Object> ok = body(List.of(time(0, 400, "DRL", holeTask), time(400, DURATION, "DRL", holeTask)),
                List.of(interval(100, 106, 6)), 0);
        Response saved = admin.put(report(shiftId), ok);
        assertThat(saved.status()).isEqualTo(200);
        assertThat(saved.str("times[0].interval.serviceId")).isEqualTo(hole);
        assertThat(saved.str("times[0].interval.serviceCode")).isEqualTo("RP-BH1");
        assertThat(saved.at("times[0].drilling")).isEqualTo(true);
        assertThat(saved.at("times[1].interval")).isNull();
        assertThat(saved.at("intervals[0].linked")).isEqualTo(true);
        assertThat(saved.str("totals.meters")).isEqualTo("6.0");
        assertThat(((List<?>) saved.at("warnings")).stream().<Map<?, ?>>map(e -> (Map<?, ?>) e).map(e -> (Object) e.get("code")))
                .contains("drilling_without_interval");
        // Задачі для журналу — зі свердловиною (веб підставляє задачу буріння)
        assertThat(((List<?>) saved.at("taskOptions")).stream().<Map<?, ?>>map(o -> (Map<?, ?>) o)
                .filter(o -> holeTask.equals(o.get("id"))).findFirst().orElseThrow().get("serviceId")).isEqualTo(hole);
    }

    @Test
    void depthContinuesFromLastShiftAndReportLinksTasks() {
        String holeType = admin.get("/api/v1/service-types").list().stream().<Map<?, ?>>map(t -> (Map<?, ?>) t)
                .filter(t -> "drill_hole".equals(t.get("code"))).findFirst().orElseThrow().get("id").toString();
        Response hole2 = admin.post("/api/v1/projects/" + project + "/services", Map.of("typeId", holeType, "code", "RP-BH2",
                "attributes", Map.of("plannedDepth", 300)));
        String hole2Task = hole2.str("mainTaskId");
        String hole3Task = admin.post("/api/v1/projects/" + project + "/services", Map.of("typeId", holeType, "code", "RP-BH3",
                "attributes", Map.of("plannedDepth", 300))).str("mainTaskId");

        // Зміна 1: 0–30; зміна 2: 30–50; зміна 3 починає з 50 — без попередження про нестиковку
        Response firstShift = shift(today().minusDays(29));
        String first = firstShift.str("id");
        // Задачі зміни: план початку й завершення — день зміни
        for (Object task : (List<?>) admin.get("/api/v1/shifts/" + first).at("tasks")) {
            Response full = admin.get("/api/v1/tasks/" + ((Map<?, ?>) task).get("id"));
            assertThat(full.str("plannedStart")).isEqualTo(today().minusDays(29).toString());
            assertThat(full.str("plannedEnd")).isEqualTo(today().minusDays(29).toString());
        }
        assertThat(admin.get("/api/v1/tasks/" + hole2Task).str("statusCategory")).isEqualTo("new");
        admin.put(report(first), noMeters(List.of(time(0, DURATION, "DRL", hole2Task)), List.of(interval(0, 30, 29)), 0));
        // Головна задача в журналі рапорту — «В роботі», послуга теж
        assertThat(admin.get("/api/v1/tasks/" + hole2Task).str("statusCategory")).isEqualTo("active");
        assertThat(hole2.str("id")).isNotNull();
        assertThat(admin.get("/api/v1/services/" + hole2.str("id")).str("status")).isEqualTo("in_progress");
        String second = shift(today().minusDays(28)).str("id");
        assertThat(((List<?>) admin.get(report(second)).at("prefill")).stream().<Map<?, ?>>map(p -> (Map<?, ?>) p)
                .filter(p -> hole2Task.equals(p.get("taskId"))).findFirst().orElseThrow().get("depthFrom").toString())
                .startsWith("30");
        admin.put(report(second), noMeters(List.of(time(0, DURATION, "DRL", hole2Task)), List.of(interval(30, 50, 19)), 0));
        // Третя зміна — бригада бурильника, дві попередні він не бачить; «від» усе одно 50
        Response thirdShift = admin.post("/api/v1/projects/" + project + "/shifts", Map.of("assetId", rig,
                "date", today().minusDays(27).toString(), "shiftCode", "day",
                "crew", List.of(Map.of("personnelId", drillerPerson, "lead", true))));
        assertThat(thirdShift.status()).isEqualTo(201);
        String third = thirdShift.str("id");
        assertThat(((List<?>) driller.get(report(third)).at("prefill")).stream().<Map<?, ?>>map(p -> (Map<?, ?>) p)
                .filter(p -> hole2Task.equals(p.get("taskId"))).findFirst().orElseThrow().get("depthFrom").toString())
                .startsWith("50");
        Response saved = admin.put(report(third), noMeters(List.of(time(0, 300, "DRL", hole2Task), time(300, DURATION, "DRL", hole3Task)),
                List.of(interval(50, 70, 19), interval(0, 10, 9)), 0));
        assertThat(saved.status()).isEqualTo(200);
        assertThat(((List<?>) saved.at("warnings")).stream().<Map<?, ?>>map(w -> (Map<?, ?>) w).map(w -> (Object) w.get("code")))
                .doesNotContain("depth_gap");

        // Задача рапорту пов'язана з обома свердловинами; свердловина — з усіма своїми рапортами
        String reportTask = saved.str("reportTaskId");
        assertThat(related(reportTask)).contains(hole2Task, hole3Task);
        assertThat(related(hole2Task)).contains(admin.get(report(first)).str("reportTaskId"),
                admin.get(report(second)).str("reportTaskId"), reportTask);
        // Задачі послуги: першою — головна, далі рапорти з часом на неї
        List<Object> serviceTasks = admin.get("/api/v1/services/" + hole2.str("id") + "/tasks").list().stream()
                .map(t -> (Object) ((Map<?, ?>) t).get("id")).toList();
        assertThat(serviceTasks.getFirst()).isEqualTo(hole2Task);
        assertThat(serviceTasks).contains(admin.get(report(first)).str("reportTaskId"), reportTask);
        // Рядок свердловини 3 прибрали — зв'язок теж зникає
        admin.put(report(third), noMeters(List.of(time(0, DURATION, "DRL", hole2Task)), List.of(interval(50, 70, 19)),
                saved.at("version")));
        assertThat(related(reportTask)).contains(hole2Task).doesNotContain(hole3Task);
    }

    /** Без лічильників: інакше мотогодини цих змін зламають перевірку «початок = кінець попередньої» в інших тестах. */
    private Map<String, Object> noMeters(List<Map<String, Object>> times, List<Map<String, Object>> intervals, Object version) {
        Map<String, Object> body = body(times, intervals, version);
        body.put("meters", List.of());
        return body;
    }

    @Test
    void reportUsesOnlyProjectCodes() {
        String codesUrl = "/api/v1/projects/" + project + "/activity-codes";
        assertThat(driller.post(codesUrl, Map.of("codeIds", List.of(codes.get("MAINT")))).status())
                .as("коди проєкту додає лише той, хто керує проєктом").isEqualTo(403);
        assertThat(admin.delete(codesUrl + "/" + codes.get("MAINT")).status()).isEqualTo(200);
        try {
            String shiftId = shift(today().minusDays(26)).str("id");
            List<Object> allowed = List.copyOf((List<?>) admin.get(report(shiftId)).at("activityCodeIds"));
            assertThat(allowed).doesNotContain(codes.get("MAINT"));
            Response rejected = admin.put(report(shiftId), body(List.of(time(0, DURATION, "MAINT", null)), List.of(), 0));
            assertThat(rejected.field("times[0].activityCodeId")).isEqualTo("not_in_project");
        } finally {
            admin.post(codesUrl, Map.of("codeIds", List.of(codes.get("MAINT"))));
        }
        assertThat(admin.get(codesUrl).list()).extracting(c -> (Object) ((Map<?, ?>) c).get("code")).contains("MAINT");
    }

    private List<Object> related(String taskId) {
        return ((List<?>) admin.get("/api/v1/tasks/" + taskId + "/links").at("related")).stream()
                .map(r -> (Object) ((Map<?, ?>) r).get("id")).toList();
    }

    @Test
    void generateShiftsForPeriod() {
        Map<String, Object> range = Map.of("from", today().minusDays(25).toString(), "to", today().minusDays(20).toString());
        Response generated = admin.post("/api/v1/projects/" + project + "/shifts/generate", range);
        assertThat(generated.at("created")).isEqualTo(6);
        assertThat(admin.post("/api/v1/projects/" + project + "/shifts/generate", range).at("created"))
                .as("наявні пропускаються").isEqualTo(0);
        assertThat(admin.post("/api/v1/projects/" + project + "/shifts/generate",
                Map.of("from", today().toString(), "to", today().plusDays(1).toString())).field("to")).isEqualTo("in_future");
        Response board = admin.get("/api/v1/projects/" + project + "/shift-board?from=" + today().minusDays(25) + "&to="
                + today().minusDays(20));
        List<?> shifts = (List<?>) board.at("shifts");
        assertThat(shifts).hasSize(6);
        assertThat((List<?>) ((Map<?, ?>) shifts.getFirst()).get("tasks")).as("задачі зміни створено").hasSize(2);
    }

    private Response shift(LocalDate date) {
        Response shift = admin.post("/api/v1/projects/" + project + "/shifts",
                Map.of("assetId", rig, "date", date.toString(), "shiftCode", "day"));
        assertThat(shift.status()).isEqualTo(201);
        return shift;
    }

    @Test
    void consumablesBoundToCodesAndInTasks() {
        Response bentonite = admin.post("/api/v1/consumable-items", Map.of("code", "bent_rp", "name", Map.of("uk", "Бентоніт"),
                "unit", "мішок", "activityCodeIds", List.of(codes.get("DRL"))));
        assertThat(bentonite.status()).as(bentonite.toString()).isEqualTo(201);
        assertThat(bentonite.at("activityCodeIds").toString()).isEqualTo("[" + codes.get("DRL") + "]");
        String bent = bentonite.str("id");
        String diesel = items.get("diesel");

        String shiftId = shift(today().minusDays(14)).str("id");
        Map<String, Object> body = body(List.of(time(0, 400, "DRL", holeTask), time(400, DURATION, "MAINT", null)),
                List.of(interval(0, 5, 5)), 0);
        body.put("consumables", List.of(Map.of("itemId", bent, "quantity", 2)));
        assertThat(admin.put(report(shiftId), body).field("consumables[0].itemId")).as("не під рядком").isEqualTo("code_item");
        body.put("consumables", List.of(Map.of("itemId", bent, "quantity", 2, "timeIndex", 1)));
        assertThat(admin.put(report(shiftId), body).field("consumables[0].itemId")).as("рядок MAINT").isEqualTo("wrong_code");
        body.put("consumables", List.of(Map.of("itemId", bent, "quantity", 2, "timeIndex", 5)));
        assertThat(admin.put(report(shiftId), body).field("consumables[0].timeIndex")).isEqualTo("not_found");
        body.put("consumables", List.of(Map.of("itemId", diesel, "quantity", 50, "timeIndex", 0)));
        assertThat(admin.put(report(shiftId), body).field("consumables[0].itemId")).as("загальна — не під рядком")
                .isEqualTo("general_item");

        body.put("consumables", List.of(Map.of("itemId", bent, "quantity", 2, "timeIndex", 0),
                Map.of("itemId", diesel, "quantity", 50)));
        Response saved = admin.put(report(shiftId), body);
        assertThat(saved.status()).as(saved.toString()).isEqualTo(200);
        assertThat(saved.at("consumables[0].timeIndex")).isEqualTo(0);
        assertThat(saved.at("consumables[1].timeIndex")).isNull();

        // Задача: лише загальні позиції; задачі зміни — без витрат (вони в рапорті)
        String path = "/api/v1/tasks/" + holeTask + "/consumables";
        assertThat(admin.get(path).at("canEdit")).isEqualTo(true);
        assertThat(admin.put(path, Map.of("items", List.of(Map.of("itemId", bent, "quantity", 1)))).field("items[0].itemId"))
                .isEqualTo("code_item");
        Response task = admin.put(path, Map.of("items", List.of(Map.of("itemId", diesel, "quantity", 30, "comment", "генератор"))));
        assertThat(task.status()).as(task.toString()).isEqualTo(200);
        assertThat(task.str("items[0].itemCode")).isEqualTo("diesel");
        assertThat(admin.get("/api/v1/tasks/" + holeTask + "/history").list().toString()).contains("consumables");
        String reportTask = (String) ((List<?>) admin.get("/api/v1/shifts/" + shiftId).at("tasks")).stream()
                .<Map<?, ?>>map(t -> (Map<?, ?>) t).filter(t -> "shift_report".equals(t.get("typeCode")))
                .findFirst().orElseThrow().get("id");
        assertThat(admin.get("/api/v1/tasks/" + reportTask + "/consumables").at("canEdit")).isEqualTo(false);
        assertThat(admin.put("/api/v1/tasks/" + reportTask + "/consumables", Map.of("items", List.of())).str("error"))
                .isEqualTo("shift_task_consumables");
    }

    @Test
    void stockFollowsReportAndTask() {
        String diesel = items.get("diesel");
        String rigType = admin.get("/api/v1/asset-types").list().stream().<Map<?, ?>>map(t -> (Map<?, ?>) t)
                .filter(t -> "drill_rig".equals(t.get("code"))).findFirst().orElseThrow().get("id").toString();
        String rig2 = admin.post("/api/v1/assets", Map.of("typeId", rigType, "code", "RIG-RP2", "attributes", Map.of("model", "LF90")))
                .str("id");
        admin.post("/api/v1/projects/" + project + "/equipment-assignments",
                Map.of("assetId", rig2, "startDate", today().minusDays(30).toString()));
        assertThat(driller.get("/api/v1/warehouses").status()).as("виконавець склад не бачить").isEqualTo(403);
        assertThat(admin.get("/api/v1/warehouses").list().toString()).as("центральний — завжди").contains("central=true");

        // Склад бурової RIG-RP2 (не основний — інші тести списують на центральний)
        Response created = admin.post("/api/v1/warehouses", Map.of("name", "Бурова RP2", "projectId", project, "assetId", rig2));
        assertThat(created.status()).as(created.toString()).isEqualTo(201);
        assertThat(created.at("isDefault")).as("перший склад проєкту — основний").isEqualTo(true);
        String warehouse = created.str("id");
        assertThat(admin.put("/api/v1/warehouses/" + warehouse, Map.of("name", "Бурова RP2", "assetId", rig2, "isDefault", false))
                .at("isDefault")).isEqualTo(false);
        Response receipt = admin.post("/api/v1/stock/receipts", Map.of("warehouseId", warehouse, "date", today().toString(),
                "document", "ТТН-1", "lines", List.of(Map.of("itemId", diesel, "quantity", 500))));
        assertThat(receipt.status()).as(receipt.toString()).isEqualTo(201);
        assertThat(balance(warehouse, diesel)).isEqualByComparingTo("500");

        // Рапорт RIG-RP2: подано — списано зі складу бурової; повернуто в чернетку — сторно; подано знову — списано
        Response shift = admin.post("/api/v1/projects/" + project + "/shifts",
                Map.of("assetId", rig2, "date", today().minusDays(15).toString(), "shiftCode", "day"));
        String shiftId = shift.str("id");
        Map<String, Object> body = body(List.of(time(0, DURATION, "MAINT", null)), List.of(), 0);
        body.put("meters", List.of());
        Response draft = admin.put(report(shiftId), body);
        assertThat(draft.status()).as(draft.toString()).isEqualTo(200);
        assertThat(balance(warehouse, diesel)).as("чернетка не списує").isEqualByComparingTo("500");
        closeChecklist(shiftId);
        Response submitted = admin.post(report(shiftId) + "/submit", Map.of("version", draft.at("version")));
        assertThat(submitted.str("status")).as(submitted.toString()).isEqualTo("submitted");
        assertThat(balance(warehouse, diesel)).isEqualByComparingTo("380");
        Response reopened = admin.post(report(shiftId) + "/reopen", Map.of("version", submitted.at("version")));
        assertThat(balance(warehouse, diesel)).isEqualByComparingTo("500");
        assertThat(admin.get("/api/v1/stock/movements?warehouseId=" + warehouse).list().toString()).contains("reversal=true");
        admin.post(report(shiftId) + "/submit", Map.of("version", reopened.at("version")));
        assertThat(balance(warehouse, diesel)).isEqualByComparingTo("380");

        // Інвентаризація: факт 370 → коригування −10; склад із залишком в архів не йде
        Response counted = admin.post("/api/v1/stock/inventory", Map.of("warehouseId", warehouse, "date", today().toString(),
                "itemId", diesel, "actualQuantity", 370, "reason", "Недолив"));
        assertThat(new java.math.BigDecimal(counted.at("difference").toString())).isEqualByComparingTo("-10");
        assertThat(balance(warehouse, diesel)).isEqualByComparingTo("370");
        assertThat(admin.post("/api/v1/warehouses/" + warehouse + "/archive", Map.of()).str("error")).isEqualTo("warehouse_not_empty");

        // Задача: витрати списуються, коли задача виконана; знову відкрита — сторно
        Map<String, Object> type = new HashMap<>();
        type.put("code", "generator_fuel");
        type.put("name", Map.of("uk", "Заправка генератора"));
        type.put("statuses", List.of(Map.of("code", "new", "label", Map.of("uk", "Нова"), "category", "new"),
                Map.of("code", "done", "label", Map.of("uk", "Виконано"), "category", "done")));
        String typeId = admin.post("/api/v1/task-types", type).str("id");
        Response task = admin.post("/api/v1/projects/" + project + "/tasks", Map.of("typeId", typeId,
                "plannedStart", today().toString()));
        String taskId = task.str("id");
        admin.put("/api/v1/tasks/" + taskId + "/consumables", Map.of("items", List.of(Map.of("itemId", diesel, "quantity", 30))));
        assertThat(taskMovements(taskId)).isEmpty();
        Response done = admin.post("/api/v1/tasks/" + taskId + "/status", Map.of("status", "done", "version", task.at("version")));
        assertThat(done.str("statusCategory")).isEqualTo("done");
        List<Map<?, ?>> written = taskMovements(taskId);
        assertThat(written).hasSize(1);
        assertThat(new java.math.BigDecimal(written.getFirst().get("quantity").toString())).isEqualByComparingTo("-30");
        admin.post("/api/v1/tasks/" + taskId + "/status", Map.of("status", "new", "version", done.at("version")));
        assertThat(taskMovements(taskId).stream().map(m -> new java.math.BigDecimal(m.get("quantity").toString()))
                .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add)).isEqualByComparingTo("0");
    }

    private java.math.BigDecimal balance(String warehouseId, String itemId) {
        return admin.get("/api/v1/stock/balances?warehouseId=" + warehouseId + "&itemId=" + itemId).list().stream()
                .<Map<?, ?>>map(b -> (Map<?, ?>) b).map(b -> new java.math.BigDecimal(b.get("quantity").toString()))
                .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add);
    }

    private List<Map<?, ?>> taskMovements(String taskId) {
        return admin.get("/api/v1/stock/movements").list().stream().<Map<?, ?>>map(m -> (Map<?, ?>) m)
                .filter(m -> taskId.equals(m.get("taskId"))).toList();
    }

    private void closeChecklist(String shiftId) {
        Map<?, ?> checklist = ((List<?>) admin.get("/api/v1/shifts/" + shiftId).at("tasks")).stream()
                .<Map<?, ?>>map(t -> (Map<?, ?>) t).filter(t -> "shift_checklist".equals(t.get("typeCode")))
                .findFirst().orElseThrow();
        Response task = admin.get("/api/v1/tasks/" + checklist.get("id"));
        assertThat(admin.post("/api/v1/tasks/" + checklist.get("id") + "/status",
                Map.of("status", "passed", "version", task.at("version"))).str("statusCategory")).isEqualTo("done");
    }

    private Map<String, Object> body(List<Map<String, Object>> times, List<Map<String, Object>> intervals, Object version) {
        Map<String, Object> body = new HashMap<>();
        body.put("times", withIntervals(times, intervals));
        body.put("quantities", List.of());
        body.put("consumables", List.of(Map.of("itemId", items.get("diesel"), "quantity", 120)));
        body.put("meters", List.of(Map.of("assetId", rig, "startValue", 1000, "endValue", 1012)));
        body.put("version", version);
        return body;
    }

    /** Інтервали — у рядки буріння (DRL) по черзі: рядок часу = один інтервал. */
    private List<Map<String, Object>> withIntervals(List<Map<String, Object>> times, List<Map<String, Object>> intervals) {
        List<Map<String, Object>> rows = new ArrayList<>();
        int next = 0;
        for (Map<String, Object> time : times) {
            Map<String, Object> row = new HashMap<>(time);
            if (next < intervals.size() && codes.get("DRL").equals(time.get("activityCodeId"))) {
                row.put("interval", intervals.get(next++));
            }
            rows.add(row);
        }
        return rows;
    }

    private Map<String, Object> time(int start, int end, String code, String task) {
        Map<String, Object> time = new HashMap<>();
        time.put("startMinute", start);
        time.put("endMinute", end);
        time.put("activityCodeId", codes.get(code));
        time.put("taskId", task);
        return time;
    }

    private Map<String, Object> interval(double from, double to, double core) {
        Map<String, Object> interval = new HashMap<>();
        interval.put("depthFrom", from);
        interval.put("depthTo", to);
        interval.put("coreSize", "HQ");
        interval.put("coreLength", core);
        return interval;
    }

    private static String report(String shiftId) {
        return "/api/v1/shifts/" + shiftId + "/report";
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneOffset.UTC);
    }
}
