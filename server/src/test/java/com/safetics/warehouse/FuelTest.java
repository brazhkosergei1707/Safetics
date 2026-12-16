package com.safetics.warehouse;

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
 * Контроль палива: норма типу й одиниці (одиниця перекриває), очікувана витрата з мотогодин рапорту, відхилення
 * й допуск, алерт менеджерам після подання (без повтору), звіт і експорт, права.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FuelTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "fuel-test-password";
    private static final int DURATION = 720;

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    TestApi admin;
    TestApi driller;
    String project;
    String rig;
    String rigType;
    String diesel;
    String maint;
    String drillerPerson;

    @BeforeAll
    void setUp() {
        UUID company = addCompany("Fuel Co");
        String hash = passwordEncoder.encode(PASSWORD);
        addMember(company, "+380679999601", hash, "admin");
        addMember(company, "+380679999602", hash, "worker");
        addMember(company, "+380679999603", hash, "head_manager");
        admin = TestApi.loggedIn(port, "+380679999601", PASSWORD);
        TestApi hr = TestApi.loggedIn(port, "+380679999603", PASSWORD);
        admin.post("/api/v1/asset-types/install-template", Map.of("templateKey", "exploration-drilling"));
        Map<?, ?> item = admin.get("/api/v1/consumable-items").list().stream().<Map<?, ?>>map(i -> (Map<?, ?>) i)
                .filter(i -> "diesel".equals(i.get("code"))).findFirst().orElseThrow();
        assertThat(item.get("fuel")).as("дизель із шаблону — паливо").isEqualTo(true);
        diesel = item.get("id").toString();
        maint = id(admin.get("/api/v1/activity-codes").list(), "MAINT");
        rigType = id(admin.get("/api/v1/asset-types").list(), "drill_rig");

        Map<String, Object> body = new HashMap<>();
        body.put("code", "FU-A");
        body.put("name", "Fuel project");
        body.put("customerId", admin.post("/api/v1/customers", Map.of("name", "Fuel Customer")).str("id"));
        body.put("timeZone", "UTC");
        body.put("startDate", today().minusDays(30).toString());
        body.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", DURATION)));
        project = admin.post("/api/v1/projects", body).str("id");
        admin.post("/api/v1/projects/" + project + "/activity-codes", Map.of("codeIds", List.of(maint)));
        rig = admin.post("/api/v1/assets", Map.of("typeId", rigType, "code", "RIG-FU",
                "attributes", Map.of("model", "LF90", "engineHours", 1000))).str("id");
        admin.post("/api/v1/projects/" + project + "/equipment-assignments",
                Map.of("assetId", rig, "startDate", today().minusDays(30).toString()));

        Map<String, Object> person = new HashMap<>();
        person.put("fullName", "Fuel Driller");
        person.put("phone", "+380679999602");
        person.put("positionId", id(admin.get("/api/v1/positions").list(), "driller"));
        drillerPerson = hr.post("/api/v1/personnel", person).str("id");
        hr.post("/api/v1/personnel/" + drillerPerson + "/login", Map.of());
        admin.post("/api/v1/projects/" + project + "/personnel-assignments",
                Map.of("personnelId", drillerPerson, "startDate", today().minusDays(30).toString()));
        driller = TestApi.loggedIn(port, "+380679999602", PASSWORD);
    }

    @Test
    void normFactDeviationAndAlert() {
        // Норми: тип «бурова» 8 л/год, бурова RIG-FU 10 л/год з допуском 10 %
        assertThat(admin.put("/api/v1/fuel/norms", Map.of("assetTypeId", rigType, "assetId", rig, "litersPerHour", 8)).field("assetId"))
                .as("або тип, або одиниця").isEqualTo("required");
        Response typeNorm = admin.put("/api/v1/fuel/norms", Map.of("assetTypeId", rigType, "litersPerHour", 8));
        assertThat(typeNorm.status()).as(typeNorm.toString()).isEqualTo(200);
        assertThat(new BigDecimal(typeNorm.str("tolerancePct"))).as("допуск за замовчуванням").isEqualByComparingTo("15");
        String rigNorm = admin.put("/api/v1/fuel/norms", Map.of("assetId", rig, "litersPerHour", 10, "tolerancePct", 10)).str("id");
        assertThat(admin.get("/api/v1/fuel/norms").list()).hasSize(2);

        // 12 мотогодин × 10 = 120 л; факт 120 — у нормі, алерту немає
        String ok = submitted(today().minusDays(3), 120);
        // 12 мотогодин, факт 150 → +25 % > 10 % — алерт менеджерам
        String over = submitted(today().minusDays(2), 150);
        assertThat(alertTitles()).hasSize(1);
        assertThat(alertTitles().getFirst()).contains("RIG-FU").contains("150").contains("+25");

        Map<?, ?> okRow = row(ok);
        assertThat(new BigDecimal(okRow.get("engineHours").toString())).isEqualByComparingTo("12");
        assertThat(new BigDecimal(okRow.get("expected").toString())).isEqualByComparingTo("120");
        assertThat(okRow.get("exceeded")).isEqualTo(false);
        Map<?, ?> overRow = row(over);
        assertThat(new BigDecimal(overRow.get("deviation").toString())).isEqualByComparingTo("30");
        assertThat(new BigDecimal(overRow.get("deviationPct").toString())).isEqualByComparingTo("25");
        assertThat(overRow.get("exceeded")).isEqualTo(true);

        // Без норми одиниці — норма типу 8 л/год: 96 л, 120 — +25 % > 15 %
        assertThat(admin.delete("/api/v1/fuel/norms/" + rigNorm).status()).isEqualTo(204);
        okRow = row(ok);
        assertThat(new BigDecimal(okRow.get("expected").toString())).isEqualByComparingTo("96");
        assertThat(new BigDecimal(okRow.get("tolerancePct").toString())).isEqualByComparingTo("15");
        assertThat(okRow.get("exceeded")).isEqualTo(true);

        // Паливо не внесено (0 при нормі) — недовитрата −100 %, теж алерт
        submitted(today().minusDays(1), 0);
        assertThat(alertTitles()).hasSize(2).anySatisfy(t -> assertThat(t).contains("-100"));

        // Експорт і права
        TestApi.Raw xlsx = admin.raw("/api/v1/fuel/report/export?format=xlsx&projectId=" + project);
        assertThat(xlsx.status()).isEqualTo(200);
        assertThat(admin.raw("/api/v1/fuel/report/export?format=csv&from=" + today().minusDays(5)).text()).contains("RIG-FU");
        assertThat(driller.get("/api/v1/fuel/report").status()).isEqualTo(403);
        assertThat(driller.put("/api/v1/fuel/norms", Map.of("assetId", rig, "litersPerHour", 5)).status()).isEqualTo(403);
    }

    // ---------------------------------------------------------------- допоміжне

    /** Зміна з поданим рапортом: увесь час — MAINT, лічильник бурової 1000 → 1012, паливо fuel л (0 — без витрат). */
    private String submitted(LocalDate date, int fuel) {
        Response shift = admin.post("/api/v1/projects/" + project + "/shifts", Map.of("assetId", rig, "date", date.toString(),
                "shiftCode", "day", "crew", List.of(Map.of("personnelId", drillerPerson, "lead", true))));
        assertThat(shift.status()).as(shift.toString()).isEqualTo(201);
        String shiftId = shift.str("id");
        String report = "/api/v1/shifts/" + shiftId + "/report";
        Map<String, Object> body = new HashMap<>();
        body.put("times", List.of(Map.of("startMinute", 0, "endMinute", DURATION, "activityCodeId", maint)));
        body.put("quantities", List.of());
        body.put("consumables", fuel == 0 ? List.of() : List.of(Map.of("itemId", diesel, "quantity", fuel)));
        body.put("meters", List.of(Map.of("assetId", rig, "startValue", 1000, "endValue", 1012)));
        body.put("version", 0);
        Response draft = driller.put(report, body);
        assertThat(draft.status()).as(draft.toString()).isEqualTo(200);
        closeChecklist(shiftId);
        Response submitted = driller.post(report + "/submit", Map.of("version", draft.at("version")));
        assertThat(submitted.str("status")).as(submitted.toString()).isEqualTo("submitted");
        return submitted.str("reportId");
    }

    private void closeChecklist(String shiftId) {
        ((List<?>) admin.get("/api/v1/shifts/" + shiftId).at("tasks")).stream()
                .<Map<?, ?>>map(t -> (Map<?, ?>) t).filter(t -> "shift_checklist".equals(t.get("typeCode")))
                .findFirst().ifPresent(checklist -> {
                    Response task = admin.get("/api/v1/tasks/" + checklist.get("id"));
                    admin.post("/api/v1/tasks/" + checklist.get("id") + "/status", Map.of("status", "passed", "version", task.at("version")));
                });
    }

    private Map<?, ?> row(String reportId) {
        return admin.get("/api/v1/fuel/report?projectId=" + project + "&from=" + today().minusDays(10)).list().stream()
                .<Map<?, ?>>map(r -> (Map<?, ?>) r).filter(r -> reportId.equals(r.get("reportId"))).findFirst().orElseThrow();
    }

    private List<String> alertTitles() {
        return ((List<?>) admin.get("/api/v1/alerts").at("items")).stream().<Map<?, ?>>map(a -> (Map<?, ?>) a)
                .filter(a -> "fuel_deviation".equals(a.get("kind"))).map(a -> String.valueOf(a.get("title"))).toList();
    }

    private static String id(List<Object> list, String code) {
        return list.stream().<Map<?, ?>>map(o -> (Map<?, ?>) o).filter(o -> code.equals(o.get("code")))
                .findFirst().orElseThrow().get("id").toString();
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneOffset.UTC);
    }
}
