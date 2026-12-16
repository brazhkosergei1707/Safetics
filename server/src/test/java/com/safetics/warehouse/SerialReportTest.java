package com.safetics.warehouse;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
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
 * Заміна інструменту в рапорті: зняти (знос) і встановити зі складу проєкту при поданні, відкат при поверненні в
 * чернетку, заборона відкату після пізнішої дії з номером; ресурс одиниці (зміни й метри, поки встановлена).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SerialReportTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "serial-report-password";
    private static final int DURATION = 720;

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    TestApi admin;
    TestApi driller;
    String project;
    String rig;
    String bit;
    String warehouse;
    String holeTask;
    String drillerPerson;
    final Map<String, String> codes = new HashMap<>();

    @BeforeAll
    void setUp() {
        UUID company = addCompany("Serial Report Co");
        String hash = passwordEncoder.encode(PASSWORD);
        addMember(company, "+380679999801", hash, "admin");
        addMember(company, "+380679999802", hash, "worker");
        addMember(company, "+380679999803", hash, "head_manager");
        admin = TestApi.loggedIn(port, "+380679999801", PASSWORD);
        TestApi hr = TestApi.loggedIn(port, "+380679999803", PASSWORD);
        admin.post("/api/v1/asset-types/install-template", Map.of("templateKey", "exploration-drilling"));
        for (Object c : admin.get("/api/v1/activity-codes").list()) {
            codes.put((String) ((Map<?, ?>) c).get("code"), (String) ((Map<?, ?>) c).get("id"));
        }
        bit = id(admin.get("/api/v1/consumable-items").list(), "bit_hq");
        Map<String, Object> body = new HashMap<>();
        body.put("code", "SR-A");
        body.put("name", "Serial report project");
        body.put("customerId", admin.post("/api/v1/customers", Map.of("name", "SR Customer")).str("id"));
        body.put("timeZone", "UTC");
        body.put("startDate", today().minusDays(40).toString());
        body.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", DURATION)));
        project = admin.post("/api/v1/projects", body).str("id");
        admin.post("/api/v1/projects/" + project + "/activity-codes", Map.of("codeIds", List.copyOf(codes.values())));
        rig = admin.post("/api/v1/assets", Map.of("typeId", id(admin.get("/api/v1/asset-types").list(), "drill_rig"), "code", "RIG-SR",
                "attributes", Map.of("model", "LF90", "engineHours", 10))).str("id");
        admin.post("/api/v1/projects/" + project + "/equipment-assignments",
                Map.of("assetId", rig, "startDate", today().minusDays(40).toString()));
        holeTask = admin.post("/api/v1/projects/" + project + "/services", Map.of("typeId",
                id(admin.get("/api/v1/service-types").list(), "drill_hole"), "code", "SR-BH1", "attributes", Map.of("plannedDepth", 300)))
                .str("mainTaskId");
        warehouse = admin.post("/api/v1/warehouses", Map.of("name", "Склад SR", "projectId", project)).str("id");
        Map<String, Object> line = new HashMap<>();
        line.put("itemId", bit);
        line.put("quantity", 2);
        line.put("serials", List.of("B1", "B2"));
        assertThat(admin.post("/api/v1/stock/receipts", Map.of("warehouseId", warehouse, "date", today().minusDays(20).toString(),
                "lines", List.of(line))).status()).isEqualTo(201);

        Map<String, Object> person = new HashMap<>();
        person.put("fullName", "SR Driller");
        person.put("phone", "+380679999802");
        person.put("positionId", id(admin.get("/api/v1/positions").list(), "driller"));
        drillerPerson = hr.post("/api/v1/personnel", person).str("id");
        hr.post("/api/v1/personnel/" + drillerPerson + "/login", Map.of());
        admin.post("/api/v1/projects/" + project + "/personnel-assignments",
                Map.of("personnelId", drillerPerson, "startDate", today().minusDays(40).toString()));
        driller = TestApi.loggedIn(port, "+380679999802", PASSWORD);
    }

    @Test
    void replaceInReportAndResource() {
        String b1 = unit("B1");
        String b2 = unit("B2");
        assertThat(admin.post("/api/v1/stock/serials/" + b1 + "/install", Map.of("assetId", rig, "date", today().minusDays(10).toString()))
                .str("status")).isEqualTo("installed");

        // Зміна без заміни: 20 м — у ресурс B1
        String earlier = shift(today().minusDays(7));
        Response plain = driller.put(report(earlier), body(20, null, 0));
        assertThat(plain.status()).as(plain.toString()).isEqualTo(200);
        submit(earlier, plain.at("version"));

        // Зміна із заміною: зняти B1 (знос), встановити B2; встановити встановлену не можна
        String shiftId = shift(today().minusDays(5));
        assertThat(driller.put(report(shiftId), body(30, List.of(change("install", b1, null)), 0)).field("serials[0].unitId"))
                .isEqualTo("not_in_stock");
        Response draft = driller.put(report(shiftId), body(30, List.of(change("remove", b1, "Знос матриці"), change("install", b2, null)), 0));
        assertThat(draft.status()).as(draft.toString()).isEqualTo(200);
        Response view = driller.get(report(shiftId) + "/serials");
        assertThat((List<?>) view.at("rows")).hasSize(2);
        assertThat(view.at("applied")).isEqualTo(false);
        assertThat(view.str("installed")).contains("B1");
        assertThat(view.str("available")).contains("B2");
        assertThat(status("B1")).as("чернетка нічого не змінює").isEqualTo("installed");

        Response submitted = submit(shiftId, draft.at("version"));
        assertThat(status("B1")).isEqualTo("written_off");
        assertThat(status("B2")).isEqualTo("installed");
        assertThat(balance()).isEqualByComparingTo("0");
        assertThat(driller.get(report(shiftId) + "/serials").at("applied")).isEqualTo(true);

        // Ресурс: B1 — зміна −7 (20 м), день заміни — новій; B2 — зміна −5 (30 м)
        Response r1 = admin.get("/api/v1/stock/serials/" + b1 + "/resource");
        assertThat(r1.at("shifts")).isEqualTo(1);
        assertThat(new BigDecimal(r1.str("metres"))).isEqualByComparingTo("20");
        assertThat(new BigDecimal(admin.get("/api/v1/stock/serials/" + b2 + "/resource").str("metres"))).isEqualByComparingTo("30");
        assertThat(admin.get("/api/v1/stock/serials/resource?itemId=" + bit).list()).hasSize(2);
        assertThat(admin.raw("/api/v1/stock/serials/resource/export?format=csv").text()).contains("B1");

        // Повернути в чернетку — відкат: B1 знову на буровій, B2 на складі
        Response reopened = admin.post(report(shiftId) + "/reopen", Map.of("version", submitted.at("version")));
        assertThat(reopened.str("status")).as(reopened.toString()).isEqualTo("draft");
        assertThat(status("B1")).isEqualTo("installed");
        assertThat(status("B2")).isEqualTo("in_stock");
        assertThat(balance()).isEqualByComparingTo("1");
        assertThat(admin.get("/api/v1/stock/serials/" + b1 + "/history").list().stream()
                .map(e -> String.valueOf(((Map<?, ?>) e).get("kind"))).toList()).containsExactly("receipt", "install");

        // Знову подати; потім B2 зняли на складі — відкат рапорту вже неможливий
        submitted = submit(shiftId, reopened.at("version"));
        assertThat(status("B2")).isEqualTo("installed");
        admin.post("/api/v1/stock/serials/" + b2 + "/remove", Map.of("date", today().toString(), "writeOff", false));
        Response blocked = admin.post(report(shiftId) + "/reopen", Map.of("version", submitted.at("version")));
        assertThat(blocked.str("error")).as(blocked.toString()).isEqualTo("serial_changed");
        assertThat(admin.get(report(shiftId)).str("status")).isEqualTo("submitted");
    }

    // ---------------------------------------------------------------- допоміжне

    private Response submit(String shiftId, Object version) {
        closeChecklist(shiftId);
        Response submitted = driller.post(report(shiftId) + "/submit", Map.of("version", version));
        assertThat(submitted.str("status")).as(submitted.toString()).isEqualTo("submitted");
        return submitted;
    }

    private Map<String, Object> body(double metres, List<Map<String, Object>> serials, Object version) {
        Map<String, Object> drill = new HashMap<>();
        drill.put("startMinute", 0);
        drill.put("endMinute", 600);
        drill.put("activityCodeId", codes.get("DRL"));
        drill.put("taskId", holeTask);
        Map<String, Object> interval = new HashMap<>();
        interval.put("depthFrom", 0);
        interval.put("depthTo", metres);
        interval.put("coreSize", "HQ");
        interval.put("coreLength", metres);
        drill.put("interval", interval);
        Map<String, Object> maint = new HashMap<>();
        maint.put("startMinute", 600);
        maint.put("endMinute", DURATION);
        maint.put("activityCodeId", codes.get("MAINT"));
        Map<String, Object> body = new HashMap<>();
        body.put("times", List.of(drill, maint));
        body.put("quantities", List.of());
        body.put("consumables", List.of());
        body.put("meters", List.of());
        body.put("version", version);
        body.put("serials", serials);
        return body;
    }

    private static Map<String, Object> change(String action, String unitId, String writeOffReason) {
        Map<String, Object> change = new HashMap<>();
        change.put("action", action);
        change.put("unitId", unitId);
        change.put("writeOff", writeOffReason != null);
        change.put("comment", writeOffReason);
        return change;
    }

    private String shift(LocalDate date) {
        Response shift = admin.post("/api/v1/projects/" + project + "/shifts", Map.of("assetId", rig, "date", date.toString(),
                "shiftCode", "day", "crew", List.of(Map.of("personnelId", drillerPerson, "lead", true))));
        assertThat(shift.status()).as(shift.toString()).isEqualTo(201);
        return shift.str("id");
    }

    private void closeChecklist(String shiftId) {
        ((List<?>) admin.get("/api/v1/shifts/" + shiftId).at("tasks")).stream()
                .<Map<?, ?>>map(t -> (Map<?, ?>) t).filter(t -> "shift_checklist".equals(t.get("typeCode")))
                .findFirst().ifPresent(checklist -> {
                    Response task = admin.get("/api/v1/tasks/" + checklist.get("id"));
                    if (!"passed".equals(task.str("status"))) {
                        admin.post("/api/v1/tasks/" + checklist.get("id") + "/status", Map.of("status", "passed", "version", task.at("version")));
                    }
                });
    }

    private String unit(String serial) {
        return admin.get("/api/v1/stock/serials?q=" + serial).list().stream().<Map<?, ?>>map(u -> (Map<?, ?>) u)
                .filter(u -> serial.equals(u.get("serialNo"))).findFirst().orElseThrow().get("id").toString();
    }

    private String status(String serial) {
        return admin.get("/api/v1/stock/serials?q=" + serial).list().stream().<Map<?, ?>>map(u -> (Map<?, ?>) u)
                .filter(u -> serial.equals(u.get("serialNo"))).findFirst().orElseThrow().get("status").toString();
    }

    private BigDecimal balance() {
        List<BigDecimal> values = new ArrayList<>();
        for (Object b : admin.get("/api/v1/stock/balances?warehouseId=" + warehouse + "&itemId=" + bit).list()) {
            values.add(new BigDecimal(((Map<?, ?>) b).get("quantity").toString()));
        }
        return values.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static String report(String shiftId) {
        return "/api/v1/shifts/" + shiftId + "/report";
    }

    private static String id(List<Object> list, String code) {
        return list.stream().<Map<?, ?>>map(x -> (Map<?, ?>) x).filter(x -> code.equals(x.get("code"))).findFirst().orElseThrow()
                .get("id").toString();
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneOffset.UTC);
    }
}
