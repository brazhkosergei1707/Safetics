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
import com.safetics.core.tenancy.TenantContext;

/**
 * Прогноз днів запасу: витрата задачі за 14 днів → середня за добу, дні запасу, статус за налаштуваннями
 * компанії й складу, рекомендована кількість; алерт при погіршенні (після виконання задачі й ранкової перевірки).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ForecastTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "forecast-test-password";

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    ForecastService forecast;

    UUID company;
    TestApi admin;
    String project;
    String diesel;
    String warehouse;

    @BeforeAll
    void setUp() {
        company = addCompany("Forecast Co");
        addMember(company, "+380679999401", passwordEncoder.encode(PASSWORD), "admin");
        admin = TestApi.loggedIn(port, "+380679999401", PASSWORD);
        admin.post("/api/v1/asset-types/install-template", Map.of("templateKey", "exploration-drilling"));
        diesel = admin.get("/api/v1/consumable-items").list().stream().<Map<?, ?>>map(i -> (Map<?, ?>) i)
                .filter(i -> "diesel".equals(i.get("code"))).findFirst().orElseThrow().get("id").toString();
        Map<String, Object> body = new HashMap<>();
        body.put("code", "FC-A");
        body.put("name", "Forecast project");
        body.put("customerId", admin.post("/api/v1/customers", Map.of("name", "Forecast Customer")).str("id"));
        body.put("timeZone", "UTC");
        body.put("startDate", today().minusDays(30).toString());
        body.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", 720)));
        project = admin.post("/api/v1/projects", body).str("id");
        warehouse = admin.post("/api/v1/warehouses", Map.of("name", "Склад FC", "projectId", project)).str("id");
        admin.post("/api/v1/stock/receipts", Map.of("warehouseId", warehouse, "date", today().minusDays(10).toString(),
                "lines", List.of(Map.of("itemId", diesel, "quantity", 200))));
    }

    @Test
    void forecastStatusAndAlerts() {
        // Компанія: термін поставки 20 днів, страховий запас 10
        assertThat(admin.put("/api/v1/stock/policies", Map.of("itemId", diesel, "leadDays", 20, "safetyDays", 10)).status())
                .isEqualTo(200);

        // Задача витратила 70 л (основний склад проєкту) → 5 л/добу, 130 л → 26 днів < 30: «увага»
        Map<String, Object> type = new HashMap<>();
        type.put("code", "fuel_gen_fc");
        type.put("name", Map.of("uk", "Заправка"));
        type.put("statuses", List.of(Map.of("code", "new", "label", Map.of("uk", "Нова"), "category", "new"),
                Map.of("code", "done", "label", Map.of("uk", "Виконано"), "category", "done")));
        String typeId = admin.post("/api/v1/task-types", type).str("id");
        Response task = admin.post("/api/v1/projects/" + project + "/tasks", Map.of("typeId", typeId, "plannedStart", today().toString()));
        assertThat(task.status()).as(task.toString()).isEqualTo(201);
        Response consumed = admin.put("/api/v1/tasks/" + task.str("id") + "/consumables",
                Map.of("items", List.of(Map.of("itemId", diesel, "quantity", 70))));
        assertThat(consumed.status()).as(consumed.toString()).isEqualTo(200);
        Response done = admin.post("/api/v1/tasks/" + task.str("id") + "/status", Map.of("status", "done", "version", task.at("version")));
        assertThat(done.str("statusCategory")).as(done.toString()).isEqualTo("done");
        assertThat(admin.get("/api/v1/stock/movements?warehouseId=" + warehouse).list().toString()).as("витрата задачі на складі проєкту")
                .contains("kind=task");

        Map<?, ?> row = row();
        assertThat(new BigDecimal(row.get("dailyUse").toString())).isEqualByComparingTo("5");
        assertThat(new BigDecimal(row.get("daysLeft").toString())).isEqualByComparingTo("26");
        assertThat(row.get("status")).isEqualTo("warning");
        assertThat(new BigDecimal(row.get("recommended").toString())).as("5 × 30 − 130").isEqualByComparingTo("20");
        assertThat(alertKinds()).contains("stock_warning");

        // Склад: термін 30 днів → «критично»; ранкова перевірка — новий алерт, повторна — без нового
        admin.put("/api/v1/stock/policies", Map.of("warehouseId", warehouse, "itemId", diesel, "leadDays", 30));
        row = row();
        assertThat(row.get("status")).isEqualTo("critical");
        assertThat(row.get("ownPolicy")).isEqualTo(true);
        assertThat(row.get("safetyDays")).as("страховий запас — з налаштувань компанії").isEqualTo(10);
        assertThat(TenantContext.callAs(company, null, () -> forecast.checkAlerts(null))).isEqualTo(1);
        assertThat(TenantContext.callAs(company, null, () -> forecast.checkAlerts(null))).isZero();
        assertThat(alertKinds()).contains("stock_critical");
    }

    private Map<?, ?> row() {
        return admin.get("/api/v1/stock/forecast?warehouseId=" + warehouse).list().stream().<Map<?, ?>>map(r -> (Map<?, ?>) r)
                .filter(r -> diesel.equals(r.get("itemId"))).findFirst().orElseThrow();
    }

    private List<String> alertKinds() {
        return ((List<?>) admin.get("/api/v1/alerts").at("items")).stream()
                .map(a -> String.valueOf(((Map<?, ?>) a).get("kind"))).toList();
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneOffset.UTC);
    }
}
