package com.safetics.reports;

import static org.assertj.core.api.Assertions.assertThat;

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
 * Вид обсягу коду операції: код «кількість, м²» з полем рядка, тип послуги в гектарах з обсягом за
 * договором. У рядку — м² (база), у рапорті, зведеному звіті й прогресі послуги — га; продуктивність,
 * перевірки (кількість > 0, задача послуги, розмірність, поля рядка), попередження (без значення, понад
 * договір). DRL після міграції — «інтервал, м» з полями «Типорозмір» і «Керн».
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class VolumeTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "volume-test-password";
    private static final int DURATION = 720;

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    TestApi admin;
    String project;
    String rig;
    String clearing;
    String clearingTask;
    String holeTask;
    Map<String, String> codes = new HashMap<>();

    @BeforeAll
    void setUp() {
        UUID company = addCompany("Volume Co");
        addMember(company, "+380679960001", passwordEncoder.encode(PASSWORD), "admin");
        admin = TestApi.loggedIn(port, "+380679960001", PASSWORD);
        admin.post("/api/v1/asset-types/install-template", Map.of("templateKey", "exploration-drilling"));

        Response code = admin.post("/api/v1/activity-codes", Map.of("code", "CLR",
                "name", Map.of("uk", "Очищення ділянки", "en", "Area clearing"), "category", "productive",
                "volumeKind", "quantity", "unit", "m2",
                "lineFields", List.of(Map.of("key", "method", "label", Map.of("uk", "Спосіб", "en", "Method"),
                        "type", "enum", "required", true, "options", List.of("manual", "mechanical")))));
        assertThat(code.status()).isEqualTo(201);
        assertThat(code.str("volumeKind")).isEqualTo("quantity");
        assertThat(code.str("unit")).isEqualTo("m2");
        assertThat(code.at("drilling")).isEqualTo(false);
        for (Object c : admin.get("/api/v1/activity-codes").list()) {
            codes.put((String) ((Map<?, ?>) c).get("code"), (String) ((Map<?, ?>) c).get("id"));
        }

        Response type = admin.post("/api/v1/service-types", Map.of("code", "area_clearing",
                "name", Map.of("uk", "Очищення ділянки"), "fields", List.of(), "unit", "ha", "contractQuantity", 2));
        assertThat(type.status()).isEqualTo(201);
        assertThat(num(type.at("contractQuantity"))).isEqualTo(2.0);

        String rigType = admin.get("/api/v1/asset-types").list().stream().<Map<?, ?>>map(t -> (Map<?, ?>) t)
                .filter(t -> "drill_rig".equals(t.get("code"))).findFirst().orElseThrow().get("id").toString();
        String holeType = admin.get("/api/v1/service-types").list().stream().<Map<?, ?>>map(t -> (Map<?, ?>) t)
                .filter(t -> "drill_hole".equals(t.get("code"))).findFirst().orElseThrow().get("id").toString();
        String customer = admin.post("/api/v1/customers", Map.of("name", "Volume Customer")).str("id");
        Map<String, Object> body = new HashMap<>();
        body.put("code", "VL-A");
        body.put("name", "Volume project");
        body.put("customerId", customer);
        body.put("timeZone", "UTC");
        body.put("startDate", "2025-01-01");
        body.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", DURATION)));
        project = admin.post("/api/v1/projects", body).str("id");
        admin.post("/api/v1/projects/" + project + "/activity-codes", Map.of("codeIds", List.copyOf(codes.values())));
        rig = admin.post("/api/v1/assets", Map.of("typeId", rigType, "code", "RIG-VL", "attributes", Map.of("model", "LF90")))
                .str("id");
        admin.post("/api/v1/projects/" + project + "/equipment-assignments", Map.of("assetId", rig, "startDate", "2025-01-01"));

        Response service = admin.post("/api/v1/projects/" + project + "/services",
                Map.of("typeId", type.str("id"), "code", "AREA-1", "attributes", Map.of()));
        assertThat(service.status()).isEqualTo(201);
        assertThat(service.str("unit")).isEqualTo("ha");
        assertThat(num(service.at("typeContractQuantity"))).isEqualTo(2.0);
        clearing = service.str("id");
        clearingTask = service.str("mainTaskId");
        holeTask = admin.post("/api/v1/projects/" + project + "/services",
                Map.of("typeId", holeType, "code", "VL-BH1", "attributes", Map.of("plannedDepth", 100))).str("mainTaskId");
    }

    @Test
    void drillingCodeIsIntervalInMeters() {
        Map<?, ?> drl = admin.get("/api/v1/activity-codes").list().stream().<Map<?, ?>>map(c -> (Map<?, ?>) c)
                .filter(c -> "DRL".equals(c.get("code"))).findFirst().orElseThrow();
        assertThat(drl.get("volumeKind")).isEqualTo("interval");
        assertThat(drl.get("unit")).isEqualTo("m");
        assertThat(drl.get("drilling")).isEqualTo(true);
        assertThat(((List<?>) drl.get("lineFields")).stream().map(f -> (Object) ((Map<?, ?>) f).get("key")).toList())
                .containsExactly("coreSize", "coreLength");

        // Старий формат: drilling = true → інтервал, м; одиниця інтервалу — завжди метри
        Response legacy = admin.post("/api/v1/activity-codes", Map.of("code", "DRL2", "name", Map.of("uk", "Буріння 2"),
                "category", "productive", "drilling", true));
        assertThat(legacy.str("volumeKind")).isEqualTo("interval");
        assertThat(legacy.str("unit")).isEqualTo("m");
        assertThat((List<?>) legacy.at("lineFields")).hasSize(2);
        Response noUnit = admin.post("/api/v1/activity-codes", Map.of("code", "QTY", "name", Map.of("uk", "Кількість"),
                "category", "productive", "volumeKind", "quantity"));
        assertThat(noUnit.status()).isEqualTo(400);
        assertThat(noUnit.field("unit")).isEqualTo("required");
        Response badUnit = admin.post("/api/v1/activity-codes", Map.of("code", "QTY", "name", Map.of("uk", "Кількість"),
                "category", "productive", "volumeKind", "quantity", "unit", "km"));
        assertThat(badUnit.field("unit")).isEqualTo("invalid_option");
    }

    @Test
    void quantityInSquareMetersReportedInHectares() {
        String shift = shift("2025-08-04");
        Response saved = save(shift, List.of(
                volumeTime(0, 300, "CLR", clearingTask, 5000, "manual"),
                volumeTime(300, DURATION, "CLR", clearingTask, 12000, "mechanical")), 0);
        assertThat(saved.status()).isEqualTo(200);
        assertThat(num(saved.at("times[0].volume.quantity"))).isEqualTo(5000.0);
        assertThat(saved.str("times[0].volume.unit")).isEqualTo("m2");
        assertThat(num(saved.at("times[0].volume.serviceQuantity"))).isEqualTo(0.5);
        assertThat(saved.str("times[0].volume.serviceUnit")).isEqualTo("ha");
        assertThat(saved.str("times[0].volume.fields.method")).isEqualTo("manual");
        assertThat(saved.str("times[0].volumeKind")).isEqualTo("quantity");
        assertThat(num(saved.at("totals.volumes[0].quantity"))).isEqualTo(1.7);
        assertThat(saved.str("totals.volumes[0].unit")).isEqualTo("ha");
        assertThat(num(saved.at("totals.volumes[0].minutes"))).isEqualTo(720.0);
        assertThat(num(saved.at("totals.volumes[0].productivity"))).isEqualTo(0.142);
        assertThat(issues(saved, "warnings")).doesNotContain("over_contract");
        submit(shift, saved);

        Response progress = admin.get("/api/v1/services/" + clearing + "/progress");
        assertThat(progress.str("unit")).isEqualTo("ha");
        assertThat(num(progress.at("done"))).isEqualTo(1.7);
        assertThat(num(progress.at("contract"))).isEqualTo(2.0);
        assertThat(num(progress.at("remaining"))).isEqualTo(0.3);
        assertThat(num(progress.at("percent"))).isEqualTo(85.0);
        assertThat(progress.at("overContract")).isEqualTo(false);

        // Зведений звіт: м² → га за послугою, продуктивність, розбивка за кодом і полем рядка
        Response summary = admin.get("/api/v1/reports/summary?projectId=" + project
                + "&from=2025-08-01&to=2025-08-31&period=month&depthStep=100&includeDrafts=false");
        assertThat(summary.status()).isEqualTo(200);
        Map<?, ?> row = (Map<?, ?>) ((List<?>) summary.at("rows")).getFirst();
        Map<?, ?> volume = (Map<?, ?>) ((List<?>) row.get("volumes")).getFirst();
        assertThat(volume.get("serviceCode")).isEqualTo("AREA-1");
        assertThat(volume.get("unit")).isEqualTo("ha");
        assertThat(num(volume.get("quantity"))).isEqualTo(1.7);
        assertThat(num(volume.get("minutes"))).isEqualTo(720.0);
        assertThat(num(volume.get("productivity"))).isEqualTo(0.142);
        assertThat(((List<?>) row.get("quantities")).stream().map(q -> (Map<?, ?>) q)
                .filter(q -> "ha".equals(q.get("unit"))).map(q -> num(q.get("quantity"))).toList()).containsExactly(1.7);
        assertThat(((List<?>) row.get("breakdown")).stream().map(b -> (Map<?, ?>) b)
                .map(b -> b.get("activityCode") + " " + b.get("unit") + " " + ((Map<?, ?>) b.get("fields")).get("method")
                        + " " + num(b.get("quantity")))
                .toList()).containsExactlyInAnyOrder("CLR m2 manual 5000.0", "CLR m2 mechanical 12000.0");

        // Понад договір: 1,7 + 0,4 га > 2 га — попередження
        String next = shift("2025-08-05");
        Response over = save(next, List.of(volumeTime(0, DURATION, "CLR", clearingTask, 4000, "manual")), 0);
        assertThat(issues(over, "warnings")).contains("over_contract");
        Response after = admin.get("/api/v1/services/" + clearing + "/progress");
        assertThat(num(after.at("done"))).isEqualTo(2.1);
        assertThat(num(after.at("remaining"))).isEqualTo(0.0);
        assertThat(after.at("overContract")).isEqualTo(true);

        // Код у рапортах: вид обсягу не змінюється
        Response change = admin.put("/api/v1/activity-codes/" + codes.get("CLR"), Map.of("code", "CLR",
                "name", Map.of("uk", "Очищення"), "category", "productive", "volumeKind", "none"));
        assertThat(change.status()).isEqualTo(400);
        assertThat(change.field("volumeKind")).isEqualTo("in_use");
        // Інша одиниця тієї ж розмірності — можна: обсяги зберігаються в м²
        Response hectares = admin.put("/api/v1/activity-codes/" + codes.get("CLR"), Map.of("code", "CLR",
                "name", Map.of("uk", "Очищення"), "category", "productive", "volumeKind", "quantity", "unit", "ha"));
        assertThat(hectares.status()).isEqualTo(200);
        assertThat(num(admin.get("/api/v1/shifts/" + shift + "/report").at("times[0].volume.quantity"))).isEqualTo(0.5);
        admin.put("/api/v1/activity-codes/" + codes.get("CLR"), Map.of("code", "CLR",
                "name", Map.of("uk", "Очищення"), "category", "productive", "volumeKind", "quantity", "unit", "m2"));
    }

    @Test
    void volumeRowChecks() {
        String shift = shift("2025-09-01");
        assertThat(save(shift, List.of(volumeTime(0, DURATION, "CLR", clearingTask, 0, "manual")), 0)
                .field("times[0].volume.quantity")).isEqualTo("too_small");
        assertThat(save(shift, List.of(volumeTime(0, DURATION, "CLR", null, 10, "manual")), 0)
                .field("times[0].taskId")).isEqualTo("required");
        assertThat(save(shift, List.of(volumeTime(0, DURATION, "CLR", holeTask, 10, "manual")), 0)
                .field("times[0].taskId")).isEqualTo("dimension_mismatch");
        // Тип послуги з одиницею без розмірності («замовлення») — як без одиниці: код з кількістю можна
        String orderType = admin.post("/api/v1/service-types", Map.of("code", "pump_order", "name", Map.of("uk", "Монтаж насоса"),
                "fields", List.of(), "unit", "order")).str("id");
        String orderTask = admin.post("/api/v1/projects/" + project + "/services",
                Map.of("typeId", orderType, "code", "VL-PUMP", "attributes", Map.of())).str("mainTaskId");
        assertThat(save(shift("2025-09-02"), List.of(volumeTime(0, DURATION, "CLR", orderTask, 10, "manual")), 0).status())
                .isEqualTo(200);
        assertThat(save(shift, List.of(volumeTime(0, DURATION, "CLR", clearingTask, 10, null)), 0)
                .field("times[0].volume.fields.method")).isEqualTo("required");
        assertThat(save(shift, List.of(volumeTime(0, DURATION, "CLR", clearingTask, 10, "by_hand")), 0)
                .field("times[0].volume.fields.method")).isEqualTo("invalid_option");
        assertThat(save(shift, List.of(volumeTime(0, DURATION, "MAINT", clearingTask, 10, "manual")), 0)
                .field("times[0].volume")).isEqualTo("not_volume");

        // Код з обсягом без значення — попередження, задача не обов'язкова
        Response empty = save(shift, List.of(time(0, DURATION, "CLR", null)), 0);
        assertThat(empty.status()).isEqualTo(200);
        assertThat(issues(empty, "warnings")).contains("volume_without_value");
        assertThat(((List<?>) empty.at("totals.volumes"))).isEmpty();
    }

    private String shift(String date) {
        Response shift = admin.post("/api/v1/projects/" + project + "/shifts",
                Map.of("assetId", rig, "date", date, "shiftCode", "day"));
        assertThat(shift.status()).isEqualTo(201);
        return shift.str("id");
    }

    private Response save(String shift, List<Map<String, Object>> times, int version) {
        Map<String, Object> body = new HashMap<>();
        body.put("times", times);
        body.put("quantities", List.of());
        body.put("consumables", List.of());
        body.put("meters", List.of());
        body.put("version", version);
        return admin.put("/api/v1/shifts/" + shift + "/report", body);
    }

    private void submit(String shiftId, Response saved) {
        Map<?, ?> checklist = ((List<?>) admin.get("/api/v1/shifts/" + shiftId).at("tasks")).stream()
                .<Map<?, ?>>map(t -> (Map<?, ?>) t).filter(t -> "shift_checklist".equals(t.get("typeCode")))
                .findFirst().orElseThrow();
        Response task = admin.get("/api/v1/tasks/" + checklist.get("id"));
        admin.post("/api/v1/tasks/" + checklist.get("id") + "/status", Map.of("status", "passed", "version", task.at("version")));
        assertThat(admin.post("/api/v1/shifts/" + shiftId + "/report/submit", Map.of("version", saved.at("version")))
                .str("status")).isEqualTo("submitted");
    }

    private Map<String, Object> time(int start, int end, String code, String task) {
        Map<String, Object> time = new HashMap<>();
        time.put("startMinute", start);
        time.put("endMinute", end);
        time.put("activityCodeId", codes.get(code));
        time.put("taskId", task);
        return time;
    }

    private Map<String, Object> volumeTime(int start, int end, String code, String task, double quantity, String method) {
        Map<String, Object> time = time(start, end, code, task);
        Map<String, Object> fields = new HashMap<>();
        if (method != null) {
            fields.put("method", method);
        }
        time.put("volume", Map.of("quantity", quantity, "fields", fields));
        return time;
    }

    private static List<String> issues(Response report, String kind) {
        List<String> codes = new ArrayList<>();
        ((List<?>) report.at(kind)).forEach(i -> codes.add((String) ((Map<?, ?>) i).get("code")));
        return codes;
    }

    private static double num(Object value) {
        return value == null ? Double.NaN : ((Number) value).doubleValue();
    }
}
