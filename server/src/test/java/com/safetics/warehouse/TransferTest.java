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
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.safetics.AbstractIntegrationTest;
import com.safetics.TestApi;
import com.safetics.TestApi.Response;

/**
 * Переміщення й заявки: заявка складу проєкту → переміщення з центрального за заявкою (мінус у відправника,
 * «в дорозі» в отримувача) → отримання з розбіжністю (причина обов'язкова, задача менеджеру проєкту, заявка
 * частково виконана) → надходження за заявкою (виконано); скасоване переміщення — сторно.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TransferTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "transfer-test-password";

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    TestApi admin;
    UUID managerId;
    String diesel;
    String central;
    String site;
    String projectId;
    UUID company;
    String hash;

    @BeforeAll
    void setUp() {
        company = addCompany("Transfer Co");
        hash = passwordEncoder.encode(PASSWORD);
        addMember(company, "+380679999301", hash, "admin");
        managerId = addMember(company, "+380679999302", hash, "manager");
        admin = TestApi.loggedIn(port, "+380679999301", PASSWORD);
        admin.post("/api/v1/asset-types/install-template", Map.of("templateKey", "exploration-drilling"));
        diesel = admin.get("/api/v1/consumable-items").list().stream().<Map<?, ?>>map(i -> (Map<?, ?>) i)
                .filter(i -> "diesel".equals(i.get("code"))).findFirst().orElseThrow().get("id").toString();

        Map<String, Object> body = new HashMap<>();
        body.put("code", "TR-A");
        body.put("name", "Transfer project");
        body.put("customerId", admin.post("/api/v1/customers", Map.of("name", "Transfer Customer")).str("id"));
        body.put("timeZone", "UTC");
        body.put("startDate", today().minusDays(30).toString());
        body.put("managerId", managerId.toString());
        body.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", 720)));
        Response project = admin.post("/api/v1/projects", body);
        assertThat(project.status()).as(project.toString()).isEqualTo(201);
        projectId = project.str("id");
        central = admin.get("/api/v1/warehouses").list().stream().<Map<?, ?>>map(w -> (Map<?, ?>) w)
                .filter(w -> Boolean.TRUE.equals(w.get("central"))).findFirst().orElseThrow().get("id").toString();
        site = admin.post("/api/v1/warehouses", Map.of("name", "Склад дільниці", "projectId", project.str("id"))).str("id");
        admin.post("/api/v1/stock/receipts", Map.of("warehouseId", central, "date", today().toString(),
                "lines", List.of(Map.of("itemId", diesel, "quantity", 1000))));
    }

    @Test
    @Order(1)
    void requestTransferReceiveWithDiscrepancy() {
        Response request = admin.post("/api/v1/stock/requests", Map.of("warehouseId", site, "neededBy", today().plusDays(5).toString(),
                "lines", List.of(Map.of("itemId", diesel, "quantity", 300))));
        assertThat(request.status()).as(request.toString()).isEqualTo(201);
        assertThat(request.str("status")).isEqualTo("created");
        String requestId = request.str("id");
        // Задача заявки — менеджеру проєкту (комірника немає), статус «Нова»
        String requestTask = request.str("taskId");
        assertThat(requestTask).isNotNull();
        assertThat(request.str("assigneeId")).isEqualTo(managerId.toString());
        Response taskView = admin.get("/api/v1/tasks/" + requestTask);
        assertThat(taskView.str("title")).contains("Заявка №").contains("Склад дільниці");
        assertThat(taskView.str("typeCode")).isEqualTo("supply_request");
        assertThat(taskView.str("statusCategory")).isEqualTo("new");
        assertThat(admin.get("/api/v1/stock/requests/assignees?warehouseId=" + site).list().toString())
                .contains("preferred=true");
        // Менеджер (не адмін) бачить той самий список
        TestApi manager = TestApi.loggedIn(port, "+380679999302", PASSWORD);
        assertThat(manager.get("/api/v1/stock/requests/assignees?warehouseId=" + site).list()).as("менеджер").isNotEmpty();
        assertThat(manager.get("/api/v1/stock/requests").list()).isNotEmpty();
        assertThat(admin.post("/api/v1/stock/requests", Map.of("warehouseId", central,
                "lines", List.of(Map.of("itemId", diesel, "quantity", 1)))).field("warehouseId")).isEqualTo("central_not_allowed");

        Response sent = admin.post("/api/v1/stock/transfers", Map.of("fromWarehouseId", central, "toWarehouseId", site,
                "sentOn", today().toString(), "requestId", requestId, "lines", List.of(Map.of("itemId", diesel, "quantity", 300))));
        assertThat(sent.status()).as(sent.toString()).isEqualTo(201);
        assertThat(sent.str("status")).isEqualTo("sent");
        String transferId = sent.str("id");
        assertThat(balance(central, "quantity")).isEqualByComparingTo("700");
        assertThat(balance(site, "inTransit")).as("в дорозі").isEqualByComparingTo("300");
        assertThat(balance(site, "quantity")).isEqualByComparingTo("0");
        assertThat(status(requestId)).isEqualTo("in_progress");
        assertThat(admin.get("/api/v1/tasks/" + requestTask).str("statusCategory")).as("заявка в роботі — задача теж").isEqualTo("active");

        String path = "/api/v1/stock/transfers/" + transferId + "/receive";
        Map<String, Object> noReason = Map.of("receivedOn", today().toString(),
                "lines", List.of(Map.of("itemId", diesel, "received", 290)));
        assertThat(admin.post(path, noReason).field("lines[0].reason")).isEqualTo("required");
        Response received = admin.post(path, Map.of("receivedOn", today().toString(),
                "lines", List.of(Map.of("itemId", diesel, "received", 290, "reason", "Пролито при перекачуванні"))));
        assertThat(received.str("status")).as(received.toString()).isEqualTo("received");
        assertThat(balance(site, "quantity")).isEqualByComparingTo("290");
        assertThat(balance(site, "inTransit")).isEqualByComparingTo("0");
        assertThat(status(requestId)).isEqualTo("partial");
        String task = received.str("discrepancyTaskId");
        assertThat(task).as("задача менеджеру").isNotNull();
        Response discrepancy = admin.get("/api/v1/tasks/" + task);
        assertThat(discrepancy.str("assigneeId")).isEqualTo(managerId.toString());
        assertThat(discrepancy.str("description")).contains("Пролито");
        assertThat(admin.post(path, noReason).str("error")).isEqualTo("transfer_not_sent");

        // Надходження за заявкою — заявка виконана
        admin.post("/api/v1/stock/receipts", Map.of("warehouseId", site, "date", today().toString(), "requestId", requestId,
                "lines", List.of(Map.of("itemId", diesel, "quantity", 10))));
        assertThat(status(requestId)).isEqualTo("done");
        assertThat(admin.get("/api/v1/tasks/" + requestTask).str("statusCategory")).isEqualTo("done");
        assertThat(admin.post("/api/v1/stock/requests/" + requestId + "/cancel", Map.of()).str("error")).isEqualTo("request_status");

        // Задачу скасовано — заявку теж
        // «Потрібно до» вчора — задача все одно створюється (прострочена)
        Response another = admin.post("/api/v1/stock/requests", Map.of("warehouseId", site, "assigneeId", managerId.toString(),
                "neededBy", today().minusDays(1).toString(), "lines", List.of(Map.of("itemId", diesel, "quantity", 5))));
        assertThat(another.status()).as(another.toString()).isEqualTo(201);
        Response anotherTask = admin.get("/api/v1/tasks/" + another.str("taskId"));
        Response cancelled = admin.post("/api/v1/tasks/" + another.str("taskId") + "/status",
                Map.of("status", "cancelled", "version", anotherTask.at("version"), "comment", "Не потрібно"));
        assertThat(cancelled.str("statusCategory")).as(cancelled.toString()).isEqualTo("cancelled");
        assertThat(status(another.str("id"))).isEqualTo("cancelled");

        // Скасоване переміщення — сторно у відправника
        String second = admin.post("/api/v1/stock/transfers", Map.of("fromWarehouseId", central, "toWarehouseId", site,
                "sentOn", today().toString(), "lines", List.of(Map.of("itemId", diesel, "quantity", 50)))).str("id");
        assertThat(balance(central, "quantity")).isEqualByComparingTo("650");
        assertThat(admin.post("/api/v1/stock/transfers/" + second + "/cancel", Map.of()).str("status")).isEqualTo("cancelled");
        assertThat(balance(central, "quantity")).isEqualByComparingTo("700");
        assertThat(admin.post("/api/v1/stock/transfers", Map.of("fromWarehouseId", site, "toWarehouseId", site,
                "sentOn", today().toString(), "lines", List.of(Map.of("itemId", diesel, "quantity", 1)))).field("toWarehouseId"))
                .isEqualTo("same_warehouse");
    }

    /** «Склад проєкту» без «Склад: перегляд»: лише в межах проєкту; заявки й отримання на склад проєкту. */
    @Test
    @Order(2)
    void projectScopedWarehouse() {
        Map<String, Object> role = new HashMap<>();
        role.put("name", "Супервайзер складу");
        role.put("baseCode", "worker");
        role.put("permissions", List.of("task.view", "project.access_all", "warehouse.project"));
        Response created = admin.post("/api/v1/roles", role);
        assertThat(created.status()).as(created.toString()).isEqualTo(201);
        // Роль на основі «Виконавця» — вхід через виконавців; тут — членство напряму
        UUID user = addMember(company, "+380679999304", hash, "worker");
        admin().sql("update membership set role_id = (select id from role where code = ? and company_id = ?) where user_id = ?")
                .params(created.str("code"), company, user).update();
        TestApi supervisor = TestApi.loggedIn(port, "+380679999304", PASSWORD);

        assertThat(supervisor.get("/api/v1/stock/balances").field("projectId")).as("без проєкту — ні").isEqualTo("required");
        assertThat(supervisor.get("/api/v1/stock/balances?projectId=" + projectId).status()).isEqualTo(200);
        assertThat(supervisor.get("/api/v1/warehouses?projectId=" + projectId).list()).hasSize(1);
        assertThat(supervisor.get("/api/v1/stock/movements?projectId=" + projectId).status()).isEqualTo(200);
        assertThat(supervisor.get("/api/v1/stock/serials?projectId=" + projectId).status()).isEqualTo(200);
        assertThat(supervisor.get("/api/v1/stock/forecast").status()).isEqualTo(403);

        Response request = supervisor.post("/api/v1/stock/requests", Map.of("warehouseId", site,
                "lines", List.of(Map.of("itemId", diesel, "quantity", 7))));
        assertThat(request.status()).as(request.toString()).isEqualTo(201);
        assertThat(supervisor.get("/api/v1/stock/requests?projectId=" + projectId).list().toString()).contains(request.str("id"));

        // Отримати переміщення на склад проєкту — можна; на центральний — ні; відправити — ні
        String in = admin.post("/api/v1/stock/transfers", Map.of("fromWarehouseId", central, "toWarehouseId", site,
                "sentOn", today().toString(), "lines", List.of(Map.of("itemId", diesel, "quantity", 7)))).str("id");
        assertThat(supervisor.get("/api/v1/stock/transfers?projectId=" + projectId).list().toString()).contains(in);
        Response got = supervisor.post("/api/v1/stock/transfers/" + in + "/receive", Map.of("receivedOn", today().toString(),
                "lines", List.of(Map.of("itemId", diesel, "received", 7))));
        assertThat(got.str("status")).as(got.toString()).isEqualTo("received");
        String out = admin.post("/api/v1/stock/transfers", Map.of("fromWarehouseId", site, "toWarehouseId", central,
                "sentOn", today().toString(), "lines", List.of(Map.of("itemId", diesel, "quantity", 1)))).str("id");
        assertThat(supervisor.post("/api/v1/stock/transfers/" + out + "/receive", Map.of("receivedOn", today().toString(),
                "lines", List.of(Map.of("itemId", diesel, "received", 1)))).status()).isEqualTo(403);
        assertThat(supervisor.post("/api/v1/stock/transfers", Map.of("fromWarehouseId", site, "toWarehouseId", central,
                "sentOn", today().toString(), "lines", List.of(Map.of("itemId", diesel, "quantity", 1)))).status()).isEqualTo(403);
    }

    private BigDecimal balance(String warehouseId, String field) {
        return admin.get("/api/v1/stock/balances?warehouseId=" + warehouseId + "&itemId=" + diesel).list().stream()
                .<Map<?, ?>>map(b -> (Map<?, ?>) b).map(b -> new BigDecimal(b.get(field).toString()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private String status(String requestId) {
        return admin.get("/api/v1/stock/requests").list().stream().<Map<?, ?>>map(r -> (Map<?, ?>) r)
                .filter(r -> requestId.equals(r.get("id"))).findFirst().orElseThrow().get("status").toString();
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneOffset.UTC);
    }
}
