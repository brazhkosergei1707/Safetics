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
 * Давальницькі матеріали: надходження замовника й власне; витрата задачі — спершу з залишку замовника проєкту,
 * решта — з власного; перевідкрита задача — сторно обох; портал замовника бачить лише свої залишки й рух.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CustomerStockTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "customer-stock-password";

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    TestApi admin;
    TestApi client;
    String customer;
    String project;
    String diesel;
    String warehouse;

    @BeforeAll
    void setUp() {
        UUID company = addCompany("Customer Stock Co");
        addMember(company, "+380679999501", passwordEncoder.encode(PASSWORD), "admin");
        admin = TestApi.loggedIn(port, "+380679999501", PASSWORD);
        admin.post("/api/v1/asset-types/install-template", Map.of("templateKey", "exploration-drilling"));
        diesel = admin.get("/api/v1/consumable-items").list().stream().<Map<?, ?>>map(i -> (Map<?, ?>) i)
                .filter(i -> "diesel".equals(i.get("code"))).findFirst().orElseThrow().get("id").toString();
        customer = admin.post("/api/v1/customers", Map.of("name", "Давальник")).str("id");
        Map<String, Object> body = new HashMap<>();
        body.put("code", "CS-A");
        body.put("name", "Customer stock");
        body.put("customerId", customer);
        body.put("timeZone", "UTC");
        body.put("startDate", today().minusDays(30).toString());
        body.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", 720)));
        project = admin.post("/api/v1/projects", body).str("id");
        warehouse = admin.post("/api/v1/warehouses", Map.of("name", "Склад CS", "projectId", project)).str("id");

        Map<String, Object> contact = new HashMap<>();
        contact.put("fullName", "Геолог давальника");
        contact.put("phone", "+380679999502");
        String contactId = admin.post("/api/v1/customers/" + customer + "/contacts", contact).str("id");
        admin.post("/api/v1/customer-contacts/" + contactId + "/portal-access", Map.of("role", "client_rep", "password", PASSWORD));
        client = TestApi.loggedIn(port, "+380679999502", PASSWORD);
    }

    @Test
    void customerStockFirstAndPortal() {
        Response own = admin.post("/api/v1/stock/receipts", Map.of("warehouseId", warehouse, "date", today().toString(),
                "lines", List.of(Map.of("itemId", diesel, "quantity", 50))));
        assertThat(own.status()).as(own.toString()).isEqualTo(201);
        Response given = admin.post("/api/v1/stock/receipts", Map.of("warehouseId", warehouse, "date", today().toString(),
                "ownerCustomerId", customer, "lines", List.of(Map.of("itemId", diesel, "quantity", 100))));
        assertThat(given.status()).as(given.toString()).isEqualTo(201);
        assertThat(balance(customer)).isEqualByComparingTo("100");
        assertThat(balance(null)).isEqualByComparingTo("50");

        // Задача з витратою 120: 100 — з давальницького, 20 — з власного
        Map<String, Object> type = new HashMap<>();
        type.put("code", "fuel_cs");
        type.put("name", Map.of("uk", "Заправка"));
        type.put("statuses", List.of(Map.of("code", "new", "label", Map.of("uk", "Нова"), "category", "new"),
                Map.of("code", "done", "label", Map.of("uk", "Виконано"), "category", "done")));
        String typeId = admin.post("/api/v1/task-types", type).str("id");
        Response task = admin.post("/api/v1/projects/" + project + "/tasks", Map.of("typeId", typeId, "plannedStart", today().toString()));
        String taskId = task.str("id");
        assertThat(admin.put("/api/v1/tasks/" + taskId + "/consumables",
                Map.of("items", List.of(Map.of("itemId", diesel, "quantity", 120)))).status()).isEqualTo(200);
        Response done = admin.post("/api/v1/tasks/" + taskId + "/status", Map.of("status", "done", "version", task.at("version")));
        assertThat(done.str("statusCategory")).as(done.toString()).isEqualTo("done");
        assertThat(balance(customer)).isEqualByComparingTo("0");
        assertThat(balance(null)).isEqualByComparingTo("30");

        // Портал: лише давальницьке — надходження 100 і витрата 100
        List<Map<?, ?>> portal = client.get("/api/v1/portal/stock/movements").list().stream().<Map<?, ?>>map(m -> (Map<?, ?>) m).toList();
        assertThat(portal).hasSize(2);
        assertThat(portal).allMatch(m -> customer.equals(m.get("ownerCustomerId")));
        assertThat(client.raw("/api/v1/portal/stock/movements/export?format=csv").status()).isEqualTo(200);
        assertThat(admin.get("/api/v1/portal/stock/balances").status()).as("портал — лише контактам замовника").isEqualTo(403);
        assertThat(client.get("/api/v1/stock/balances").status()).isEqualTo(403);

        // Знову відкрита задача — сторно обох власників
        admin.post("/api/v1/tasks/" + taskId + "/status", Map.of("status", "new", "version", done.at("version")));
        assertThat(balance(customer)).isEqualByComparingTo("100");
        assertThat(balance(null)).isEqualByComparingTo("50");
        List<?> portalBalances = client.get("/api/v1/portal/stock/balances").list();
        assertThat(portalBalances).hasSize(1);
        assertThat(new BigDecimal(((Map<?, ?>) portalBalances.getFirst()).get("quantity").toString())).isEqualByComparingTo("100");
    }

    private BigDecimal balance(String owner) {
        return admin.get("/api/v1/stock/balances?warehouseId=" + warehouse + "&itemId=" + diesel).list().stream()
                .<Map<?, ?>>map(b -> (Map<?, ?>) b)
                .filter(b -> owner == null ? b.get("ownerCustomerId") == null : owner.equals(b.get("ownerCustomerId")))
                .map(b -> new BigDecimal(b.get("quantity").toString()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneOffset.UTC);
    }
}
