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
 * Серійні одиниці: надходження з номерами (перевірки, автономери), встановлення / зняття / списання зі складу,
 * переміщення з отриманням частини номерів, інвентаризація за номерами, історія номера; залишок = номери на складі.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SerialUnitTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "serial-test-password";

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    TestApi admin;
    String bit;
    String rig;
    String warehouse;
    String central;

    @BeforeAll
    void setUp() {
        UUID company = addCompany("Serial Co");
        addMember(company, "+380679999701", passwordEncoder.encode(PASSWORD), "admin");
        admin = TestApi.loggedIn(port, "+380679999701", PASSWORD);
        admin.post("/api/v1/asset-types/install-template", Map.of("templateKey", "exploration-drilling"));
        Map<?, ?> item = admin.get("/api/v1/consumable-items").list().stream().<Map<?, ?>>map(i -> (Map<?, ?>) i)
                .filter(i -> "bit_hq".equals(i.get("code"))).findFirst().orElseThrow();
        assertThat(item.get("serialTracked")).isEqualTo(true);
        bit = item.get("id").toString();
        String rigType = admin.get("/api/v1/asset-types").list().stream().<Map<?, ?>>map(o -> (Map<?, ?>) o)
                .filter(o -> "drill_rig".equals(o.get("code"))).findFirst().orElseThrow().get("id").toString();
        rig = admin.post("/api/v1/assets", Map.of("typeId", rigType, "code", "RIG-SN",
                "attributes", Map.of("model", "LF90", "engineHours", 10))).str("id");
        Map<String, Object> body = new HashMap<>();
        body.put("code", "SN-A");
        body.put("name", "Serial project");
        body.put("customerId", admin.post("/api/v1/customers", Map.of("name", "Serial Customer")).str("id"));
        body.put("timeZone", "UTC");
        body.put("startDate", today().minusDays(30).toString());
        body.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", 720)));
        String project = admin.post("/api/v1/projects", body).str("id");
        warehouse = admin.post("/api/v1/warehouses", Map.of("name", "Склад SN", "projectId", project)).str("id");
        central = admin.get("/api/v1/warehouses").list().stream().<Map<?, ?>>map(w -> (Map<?, ?>) w)
                .filter(w -> Boolean.TRUE.equals(w.get("central"))).findFirst().orElseThrow().get("id").toString();
    }

    @Test
    void serialLifecycle() {
        // Надходження: номери обов'язкові, кількість = кількість номерів
        assertThat(receipt(2, null).field("lines[0].serials")).isEqualTo("required");
        assertThat(receipt(3, List.of("A1", "A2")).field("lines[0].quantity")).isEqualTo("serial_count");
        assertThat(receipt(2, List.of("A1", "a1")).field("lines[0].serials")).isEqualTo("duplicate");
        assertThat(receipt(2, List.of("A1", "A2")).status()).isEqualTo(201);
        assertThat(receipt(1, List.of("a2")).field("lines[0].serials")).as("номер уже в обліку").isEqualTo("exists");

        // Автономери «КОД-0001»
        List<Object> generated = admin.post("/api/v1/stock/serials/generate", Map.of("itemId", bit, "count", 2)).list();
        assertThat(generated).containsExactly("BIT_HQ-0001", "BIT_HQ-0002");
        assertThat(receipt(2, List.of("BIT_HQ-0001", "BIT_HQ-0002")).status()).isEqualTo(201);
        assertThat(admin.post("/api/v1/stock/serials/generate", Map.of("itemId", bit, "count", 1)).list())
                .containsExactly("BIT_HQ-0003");
        assertThat(balance(warehouse)).isEqualByComparingTo("4");

        // Встановити A1 на бурову: зі складу (−1); зняти на склад (+1); знову встановити й списати (знос)
        String a1 = unit("A1");
        Response installed = admin.post("/api/v1/stock/serials/" + a1 + "/install", Map.of("assetId", rig, "date", today().toString()));
        assertThat(installed.str("status")).as(installed.toString()).isEqualTo("installed");
        assertThat(installed.str("assetCode")).isEqualTo("RIG-SN");
        assertThat(balance(warehouse)).isEqualByComparingTo("3");
        assertThat(admin.post("/api/v1/stock/serials/" + a1 + "/install", Map.of("assetId", rig, "date", today().toString())).str("error"))
                .isEqualTo("serial_not_in_stock");
        assertThat(admin.post("/api/v1/stock/serials/" + a1 + "/remove", Map.of("date", today().toString(), "writeOff", false))
                .str("status")).isEqualTo("in_stock");
        assertThat(balance(warehouse)).isEqualByComparingTo("4");
        admin.post("/api/v1/stock/serials/" + a1 + "/install", Map.of("assetId", rig, "date", today().toString()));
        assertThat(admin.post("/api/v1/stock/serials/" + a1 + "/remove", Map.of("date", today().toString(), "writeOff", true))
                .field("comment")).isEqualTo("required");
        assertThat(admin.post("/api/v1/stock/serials/" + a1 + "/remove",
                Map.of("date", today().toString(), "writeOff", true, "comment", "Знос матриці")).str("status")).isEqualTo("written_off");
        assertThat(balance(warehouse)).as("знята на списання — без руху").isEqualByComparingTo("3");
        assertThat(admin.get("/api/v1/stock/serials/" + a1 + "/history").list().stream()
                .map(e -> String.valueOf(((Map<?, ?>) e).get("kind"))).toList())
                .containsExactly("receipt", "install", "remove", "install", "remove", "write_off");

        // Переміщення на центральний: A2 і BIT_HQ-0001, отримано лише A2 — BIT_HQ-0001 списано з причиною
        String a2 = unit("A2");
        String g1 = unit("BIT_HQ-0001");
        Map<String, Object> wrong = new HashMap<>();
        wrong.put("fromWarehouseId", warehouse);
        wrong.put("toWarehouseId", central);
        wrong.put("sentOn", today().toString());
        wrong.put("lines", List.of(Map.of("itemId", bit, "quantity", 2, "serials", List.of(a1, a2))));
        assertThat(admin.post("/api/v1/stock/transfers", wrong).field("lines[0].serials")).as("A1 списана").isEqualTo("not_in_stock");
        wrong.put("lines", List.of(Map.of("itemId", bit, "quantity", 2, "serials", List.of(a2, g1))));
        Response sent = admin.post("/api/v1/stock/transfers", wrong);
        assertThat(sent.status()).as(sent.toString()).isEqualTo(201);
        assertThat(unitStatus("A2")).isEqualTo("in_transit");
        assertThat(balance(warehouse)).isEqualByComparingTo("1");
        assertThat(admin.post("/api/v1/stock/transfers/" + sent.str("id") + "/receive", Map.of("receivedOn", today().toString(),
                "lines", List.of(Map.of("itemId", bit, "received", 1, "reason", "Загублено", "serials", List.of(a2))))).status())
                .isEqualTo(200);
        assertThat(unitStatus("A2")).isEqualTo("in_stock");
        assertThat(unitStatus("BIT_HQ-0001")).as("не отримано — списано").isEqualTo("written_off");
        assertThat(balance(central)).isEqualByComparingTo("1");

        // Інвентаризація складу проєкту: BIT_HQ-0002 є, знайдено N9 → 2 (було 1)
        Map<String, Object> inventory = new HashMap<>();
        inventory.put("warehouseId", warehouse);
        inventory.put("date", today().toString());
        inventory.put("itemId", bit);
        inventory.put("actualQuantity", 0);
        inventory.put("reason", "Річна інвентаризація");
        assertThat(admin.post("/api/v1/stock/inventory", inventory).field("presentSerials")).isEqualTo("required");
        inventory.put("presentSerials", List.of(unit("BIT_HQ-0002")));
        inventory.put("newSerials", List.of("N9"));
        Response counted = admin.post("/api/v1/stock/inventory", inventory);
        assertThat(new BigDecimal(counted.str("difference"))).as(counted.toString()).isEqualByComparingTo("1");
        assertThat(balance(warehouse)).isEqualByComparingTo("2");

        // Списання зі складу
        assertThat(admin.post("/api/v1/stock/serials/" + unit("N9") + "/write-off", Map.of("date", today().toString(), "reason", "Брак"))
                .str("status")).isEqualTo("written_off");
        assertThat(balance(warehouse)).isEqualByComparingTo("1");
        assertThat(admin.get("/api/v1/stock/serials?status=in_stock&warehouseId=" + warehouse).list()).hasSize(1);
        assertThat(admin.get("/api/v1/stock/movements?warehouseId=" + warehouse).list().toString()).contains("kind=install")
                .contains("kind=uninstall").contains("kind=write_off");
    }

    private Response receipt(int quantity, List<String> serials) {
        Map<String, Object> line = new HashMap<>();
        line.put("itemId", bit);
        line.put("quantity", quantity);
        line.put("serials", serials);
        return admin.post("/api/v1/stock/receipts", Map.of("warehouseId", warehouse, "date", today().toString(), "lines", List.of(line)));
    }

    private String unit(String serial) {
        return admin.get("/api/v1/stock/serials?q=" + serial).list().stream().<Map<?, ?>>map(u -> (Map<?, ?>) u)
                .filter(u -> serial.equals(u.get("serialNo"))).findFirst().orElseThrow().get("id").toString();
    }

    private String unitStatus(String serial) {
        return admin.get("/api/v1/stock/serials?q=" + serial).list().stream().<Map<?, ?>>map(u -> (Map<?, ?>) u)
                .filter(u -> serial.equals(u.get("serialNo"))).findFirst().orElseThrow().get("status").toString();
    }

    private BigDecimal balance(String warehouseId) {
        return admin.get("/api/v1/stock/balances?warehouseId=" + warehouseId + "&itemId=" + bit).list().stream()
                .<Map<?, ?>>map(b -> (Map<?, ?>) b).map(b -> new BigDecimal(b.get("quantity").toString()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneOffset.UTC);
    }
}
