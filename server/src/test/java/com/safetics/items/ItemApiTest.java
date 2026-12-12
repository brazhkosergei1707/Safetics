package com.safetics.items;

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
 * Елементи: тип «Зразок керна» з шаблону (поле-довідник «Порода»), створення з рапорту з номерами S-001,
 * обсяг коду «з реєстру елементів», прибирання з чернетки, блокування даних створення після перевірки
 * рапорту, зміна статусу з пізнішого рапорту з історією, права (задача й послуга — менеджер), обов'язкові
 * координати, портал (лише типи «видно замовнику»), експорт CSV / XLSX / GeoJSON.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ItemApiTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "item-test-password";
    private static final int DURATION = 720;

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    TestApi admin;
    TestApi hr;
    TestApi driller;
    TestApi client;
    String project;
    String rig;
    String hole;
    String holeTask;
    String drillerPerson;
    String coreType;
    Map<String, String> codes = new HashMap<>();
    Map<String, String> rocks = new HashMap<>();

    @BeforeAll
    void setUp() {
        UUID company = addCompany("Items Co");
        String hash = passwordEncoder.encode(PASSWORD);
        addMember(company, "+380679970001", hash, "admin");
        addMember(company, "+380679970002", hash, "head_manager");
        addMember(company, "+380679970003", hash, "worker");
        admin = TestApi.loggedIn(port, "+380679970001", PASSWORD);
        hr = TestApi.loggedIn(port, "+380679970002", PASSWORD);
        admin.post("/api/v1/asset-types/install-template", Map.of("templateKey", "exploration-drilling"));

        Map<?, ?> core = admin.get("/api/v1/item-types").list().stream().<Map<?, ?>>map(t -> (Map<?, ?>) t)
                .filter(t -> "core_sample".equals(t.get("code"))).findFirst().orElseThrow();
        coreType = core.get("id").toString();
        Map<?, ?> rockList = admin.get("/api/v1/lookup-lists").list().stream().<Map<?, ?>>map(l -> (Map<?, ?>) l)
                .filter(l -> "rock_type".equals(l.get("code"))).findFirst().orElseThrow();
        for (Object v : (List<?>) rockList.get("values")) {
            rocks.put((String) ((Map<?, ?>) v).get("code"), (String) ((Map<?, ?>) v).get("id"));
        }

        // Код «Відбір зразків»: обсяг — кількість створених зразків керна
        Response sampling = admin.post("/api/v1/activity-codes", Map.of("code", "SMP", "name", Map.of("uk", "Відбір зразків"),
                "category", "productive", "volumeKind", "items", "itemTypeId", coreType));
        assertThat(sampling.status()).isEqualTo(201);
        assertThat(sampling.str("unit")).isEqualTo("pcs");
        for (Object c : admin.get("/api/v1/activity-codes").list()) {
            codes.put((String) ((Map<?, ?>) c).get("code"), (String) ((Map<?, ?>) c).get("id"));
        }

        String rigType = typeId("/api/v1/asset-types", "drill_rig");
        String holeType = typeId("/api/v1/service-types", "drill_hole");
        String position = typeId("/api/v1/positions", "driller");
        String customer = admin.post("/api/v1/customers", Map.of("name", "Items Customer")).str("id");
        Map<String, Object> body = new HashMap<>();
        body.put("code", "IT-A");
        body.put("name", "Items project");
        body.put("customerId", customer);
        body.put("timeZone", "UTC");
        body.put("startDate", today().minusDays(40).toString());
        body.put("shifts", List.of(Map.of("code", "day", "name", "Day", "start", "06:00", "durationMinutes", DURATION)));
        project = admin.post("/api/v1/projects", body).str("id");
        admin.post("/api/v1/projects/" + project + "/activity-codes", Map.of("codeIds", List.copyOf(codes.values())));
        rig = admin.post("/api/v1/assets", Map.of("typeId", rigType, "code", "RIG-IT", "attributes", Map.of("model", "LF90")))
                .str("id");
        admin.post("/api/v1/projects/" + project + "/equipment-assignments",
                Map.of("assetId", rig, "startDate", today().minusDays(30).toString()));
        Response service = admin.post("/api/v1/projects/" + project + "/services", Map.of("typeId", holeType, "code", "IT-BH1",
                "attributes", Map.of("plannedDepth", 300)));
        hole = service.str("id");
        holeTask = service.str("mainTaskId");

        Map<String, Object> person = new HashMap<>();
        person.put("fullName", "Items Driller");
        person.put("phone", "+380679970003");
        person.put("positionId", position);
        drillerPerson = hr.post("/api/v1/personnel", person).str("id");
        hr.post("/api/v1/personnel/" + drillerPerson + "/login", Map.of());
        admin.post("/api/v1/projects/" + project + "/personnel-assignments",
                Map.of("personnelId", drillerPerson, "startDate", today().minusDays(30).toString()));
        driller = TestApi.loggedIn(port, "+380679970003", PASSWORD);

        String contact = admin.post("/api/v1/customers/" + customer + "/contacts",
                Map.of("fullName", "Items Geologist", "phone", "+380679970010")).str("id");
        admin.post("/api/v1/customer-contacts/" + contact + "/portal-access", Map.of("role", "client_rep", "password", "client-password"));
        client = TestApi.loggedIn(port, "+380679970010", "client-password");
    }

    @Test
    void typeAndLookupDefinition() {
        Map<?, ?> core = (Map<?, ?>) admin.get("/api/v1/item-types").list().stream()
                .filter(t -> coreType.equals(((Map<?, ?>) t).get("id"))).findFirst().orElseThrow();
        assertThat(core.get("numberPrefix")).isEqualTo("S");
        assertThat(core.get("clientVisible")).isEqualTo(true);
        assertThat(((List<?>) core.get("fields")).stream().map(f -> (Object) ((Map<?, ?>) f).get("type")).toList())
                .contains("lookup");
        // Ієрархія: граніт — у магматичних
        Map<?, ?> granite = lookupValue("granite");
        assertThat(granite.get("parentId")).isEqualTo(rocks.get("igneous"));

        Response unknown = admin.post("/api/v1/item-types", typeBody("bad_type", "B", false, false,
                List.of(Map.of("key", "x", "label", Map.of("uk", "X"), "type", "lookup", "lookup", "no_such_list"))));
        assertThat(unknown.field("fields[0].lookup")).isEqualTo("not_found");
        Response noStatuses = admin.post("/api/v1/item-types", Map.of("code", "bad_type", "name", Map.of("uk", "Б"),
                "numberPrefix", "B", "fields", List.of(), "statuses", List.of()));
        assertThat(noStatuses.field("statuses")).isEqualTo("required");
        assertThat(driller.post("/api/v1/item-types", typeBody("x_type", "X", false, false, List.of())).status())
                .isEqualTo(403);

        // Новий довідник з підзначенням; значення деактивується, а не видаляється
        Response list = admin.post("/api/v1/lookup-lists", Map.of("code", "test_list", "name", Map.of("uk", "Тест")));
        assertThat(list.status()).isEqualTo(201);
        String listId = list.str("id");
        Response parent = admin.post("/api/v1/lookup-lists/" + listId + "/values", Map.of("code", "cat", "label", Map.of("uk", "Кат")));
        String parentId = ((Map<?, ?>) ((List<?>) parent.at("values")).getFirst()).get("id").toString();
        Response child = admin.post("/api/v1/lookup-lists/" + listId + "/values",
                Map.of("parentId", parentId, "code", "model", "label", Map.of("uk", "Модель")));
        Map<?, ?> model = ((List<?>) child.at("values")).stream().<Map<?, ?>>map(v -> (Map<?, ?>) v)
                .filter(v -> "model".equals(v.get("code"))).findFirst().orElseThrow();
        assertThat(model.get("parentId")).isEqualTo(parentId);
        Response off = admin.put("/api/v1/lookup-values/" + model.get("id"),
                Map.of("code", "model", "label", Map.of("uk", "Модель"), "active", false));
        assertThat(((List<?>) off.at("values")).stream().<Map<?, ?>>map(v -> (Map<?, ?>) v)
                .filter(v -> "model".equals(v.get("code"))).findFirst().orElseThrow().get("active")).isEqualTo(false);
    }

    @Test
    void reportItemsNumberingVolumeLockAndHistory() {
        String shiftId = shift(today().minusDays(8));
        List<Map<String, Object>> times = List.of(time(0, DURATION, "SMP", holeTask));

        // Хто знайшов — лише з бригади зміни
        Response stranger = driller.put(report(shiftId), body(times, List.of(newItem(0, UUID.randomUUID().toString(),
                "granite")), 0));
        assertThat(stranger.field("items[0].foundById")).isEqualTo("not_in_crew");

        Response saved = driller.put(report(shiftId), body(times, List.of(newItem(0, drillerPerson, "granite"),
                newItem(0, drillerPerson, "basalt")), 0));
        assertThat(saved.status()).isEqualTo(200);
        List<?> items = (List<?>) saved.at("items");
        assertThat(items).hasSize(2);
        assertThat(((Map<?, ?>) items.get(0)).get("number")).isEqualTo("S-001");
        assertThat(((Map<?, ?>) items.get(1)).get("number")).isEqualTo("S-002");
        assertThat(((Map<?, ?>) items.get(0)).get("serviceCode")).as("послуга — із задачі рядка").isEqualTo("IT-BH1");
        assertThat(num(saved.at("times[0].volume.quantity"))).as("обсяг «з реєстру» — 2 шт").isEqualTo(2.0);
        assertThat(saved.str("times[0].volume.unit")).isEqualTo("pcs");
        String first = ((Map<?, ?>) items.get(0)).get("itemId").toString();
        String second = ((Map<?, ?>) items.get(1)).get("itemId").toString();

        // Прибраний з чернетки новий елемент видаляється; обсяг — 1
        Response one = driller.put(report(shiftId), body(times, List.of(existing(first, 0, "sampled")), saved.at("version")));
        assertThat(((List<?>) one.at("items"))).hasSize(1);
        assertThat(num(one.at("times[0].volume.quantity"))).isEqualTo(1.0);
        assertThat(admin.get("/api/v1/items/" + second).status()).isEqualTo(404);

        // Деактивоване значення довідника: нове з ним — не можна, збережене — лишається дійсним
        admin.put("/api/v1/lookup-values/" + rocks.get("granite"),
                Map.of("code", "granite", "label", lookupValue("granite").get("label"), "active", false));
        Response inactive = driller.put(report(shiftId), body(times, List.of(existing(first, 0, "sampled"),
                newItem(0, drillerPerson, "granite")), one.at("version")));
        assertThat(inactive.field("items[1].attributes.rockType")).isEqualTo("inactive");
        Response kept = driller.put(report(shiftId), body(times, List.of(existing(first, 0, "sampled")), one.at("version")));
        assertThat(kept.status()).isEqualTo(200);

        // Подати й перевірити (замовник): дані створення заблоковані, статус змінюється далі
        closeChecklist(shiftId);
        assertThat(driller.post(report(shiftId) + "/submit", Map.of("version", kept.at("version"))).str("status"))
                .isEqualTo("submitted");
        Response review = client.get("/api/v1/review/reports/" + shiftId);
        assertThat(((List<?>) review.at("report.items"))).as("портал бачить зразки керна").hasSize(1);
        assertThat(client.post("/api/v1/review/reports/" + shiftId + "/accept", Map.of("version", review.at("report.version")))
                .status()).isEqualTo(200);
        Response item = admin.get("/api/v1/items/" + first);
        assertThat(item.at("item.locked")).isEqualTo(true);
        Map<String, Object> moved = new HashMap<>();
        moved.put("status", "sampled");
        moved.put("attributes", item.at("item.attributes"));
        moved.put("foundById", drillerPerson);
        moved.put("latitude", 48.5);
        moved.put("longitude", 35.1);
        moved.put("version", item.at("item.version"));
        assertThat(admin.put("/api/v1/items/" + first, moved).str("error")).isEqualTo("item_locked");

        // Наступна зміна: зразок — у лабораторію
        String next = shift(today().minusDays(7));
        Response later = driller.put(report(next), body(List.of(time(0, DURATION, "MAINT", null)),
                List.of(existing(first, null, "in_lab")), 0));
        assertThat(later.status()).isEqualTo(200);
        assertThat(((Map<?, ?>) ((List<?>) later.at("items")).getFirst()).get("action")).isEqualTo("status");
        Response detail = admin.get("/api/v1/items/" + first);
        assertThat(detail.str("item.status")).isEqualTo("in_lab");
        assertThat(((List<?>) detail.at("history")).stream().map(h -> (Object) ((Map<?, ?>) h).get("action")).toList())
                .contains("create", "status");
        assertThat((List<?>) detail.at("reports")).hasSize(2);
        // Прибрати зміну з чернетки — статус повертається
        Response undone = driller.put(report(next), body(List.of(time(0, DURATION, "MAINT", null)), List.of(),
                later.at("version")));
        assertThat(undone.status()).isEqualTo(200);
        assertThat(admin.get("/api/v1/items/" + first).str("item.status")).isEqualTo("sampled");

        // Статус і поля після блокування — з картки (менеджер), з історією
        Response current = admin.get("/api/v1/items/" + first);
        Map<String, Object> status = new HashMap<>();
        status.put("status", "result_received");
        status.put("attributes", current.at("item.attributes"));
        status.put("foundById", drillerPerson);
        status.put("version", current.at("item.version"));
        Response changed = admin.put("/api/v1/items/" + first, status);
        assertThat(changed.str("status")).isEqualTo("result_received");
    }

    @Test
    void taskAndServiceRightsCoordinatesPortalAndExport() {
        // Власна послуга: нумерація S-… не залежить від порядку тестів
        Response service = admin.post("/api/v1/projects/" + project + "/services",
                Map.of("typeId", typeId("/api/v1/service-types", "drill_hole"), "code", "IT-BH2", "attributes", Map.of("plannedDepth", 100)));
        assertThat(service.status()).isEqualTo(201);
        String ownHole = service.str("id");
        String ownTask = service.str("mainTaskId");

        // Із задачі й картки послуги — менеджер і супервайзер; бурильник — ні
        Map<String, Object> request = Map.of("typeId", coreType, "attributes", Map.of("depthFrom", 5, "depthTo", 6));
        assertThat(driller.post("/api/v1/services/" + ownHole + "/items", request).status()).isEqualTo(403);
        Response fromService = admin.post("/api/v1/services/" + ownHole + "/items", request);
        assertThat(fromService.status()).isEqualTo(201);
        assertThat(fromService.str("source")).isEqualTo("service");
        assertThat(fromService.str("number")).startsWith("S-");
        Response fromTask = admin.post("/api/v1/tasks/" + ownTask + "/items", request);
        assertThat(fromTask.str("source")).isEqualTo("task");
        assertThat(fromTask.str("serviceCode")).isEqualTo("IT-BH2");

        // Внутрішній тип з обов'язковими координатами: без них — помилка; портал його не бачить
        Response hidden = admin.post("/api/v1/item-types", typeBody("finding", "F", true, false, List.of()));
        assertThat(hidden.status()).isEqualTo(201);
        String findingType = hidden.str("id");
        assertThat(admin.post("/api/v1/services/" + ownHole + "/items", Map.of("typeId", findingType)).field("latitude"))
                .isEqualTo("required");
        Response finding = admin.post("/api/v1/services/" + ownHole + "/items",
                Map.of("typeId", findingType, "latitude", 48.45, "longitude", 35.05));
        assertThat(finding.str("number")).isEqualTo("F-001");

        Response own = admin.get("/api/v1/items?projectId=" + project + "&typeId=" + findingType);
        assertThat(((Number) own.at("total")).intValue()).isEqualTo(1);
        Response portal = client.get("/api/v1/items?projectId=" + project);
        assertThat(((List<?>) portal.at("items")).stream().map(i -> (Object) ((Map<?, ?>) i).get("typeCode")).toList())
                .doesNotContain("finding").contains("core_sample");
        assertThat(client.get("/api/v1/items/" + finding.str("id")).status()).isEqualTo(404);
        assertThat(client.post("/api/v1/services/" + ownHole + "/items", request).status()).isEqualTo(403);

        // Фільтр за полем
        Response byField = admin.get("/api/v1/items?projectId=" + project + "&field=depthFrom&value=5");
        assertThat(((Number) byField.at("total")).intValue()).isGreaterThanOrEqualTo(2);

        // Експорт
        TestApi.Raw csv = admin.raw("/api/v1/items/export?format=csv&projectId=" + project + "&lang=uk");
        assertThat(csv.status()).isEqualTo(200);
        assertThat(csv.text()).contains("F-001").contains("Зразок керна");
        TestApi.Raw xlsx = admin.raw("/api/v1/items/export?format=xlsx&projectId=" + project);
        assertThat(xlsx.status()).isEqualTo(200);
        assertThat(new String(xlsx.body(), 0, 2)).isEqualTo("PK");
        TestApi.Raw geo = admin.raw("/api/v1/items/export?format=geojson&projectId=" + project);
        assertThat(geo.text()).contains("F-001").doesNotContain(fromService.str("number") + "\"");
        assertThat(admin.raw("/api/v1/items/export?format=pdf").status()).isEqualTo(400);
    }

    // ---------------------------------------------------------------- допоміжне

    private Map<?, ?> lookupValue(String code) {
        Map<?, ?> list = admin.get("/api/v1/lookup-lists").list().stream().<Map<?, ?>>map(l -> (Map<?, ?>) l)
                .filter(l -> "rock_type".equals(l.get("code"))).findFirst().orElseThrow();
        return ((List<?>) list.get("values")).stream().<Map<?, ?>>map(v -> (Map<?, ?>) v)
                .filter(v -> code.equals(v.get("code"))).findFirst().orElseThrow();
    }

    private static Map<String, Object> typeBody(String code, String prefix, boolean coordinates, boolean visible,
                                                List<Map<String, Object>> fields) {
        Map<String, Object> body = new HashMap<>();
        body.put("code", code);
        body.put("name", Map.of("uk", code));
        body.put("numberPrefix", prefix);
        body.put("fields", fields);
        body.put("statuses", List.of(Map.of("code", "found", "label", Map.of("uk", "Знайдено")),
                Map.of("code", "destroyed", "label", Map.of("uk", "Знищено"))));
        body.put("requiresCoordinates", coordinates);
        body.put("clientVisible", visible);
        return body;
    }

    private Map<String, Object> newItem(Integer timeIndex, String foundBy, String rock) {
        Map<String, Object> item = new HashMap<>();
        item.put("typeId", coreType);
        item.put("timeIndex", timeIndex);
        item.put("foundById", foundBy);
        item.put("attributes", Map.of("depthFrom", 10, "depthTo", 11, "rockType", rocks.get(rock)));
        return item;
    }

    private Map<String, Object> existing(String itemId, Integer timeIndex, String status) {
        Map<String, Object> item = new HashMap<>();
        item.put("itemId", itemId);
        item.put("timeIndex", timeIndex);
        item.put("status", status);
        item.put("foundById", drillerPerson);
        item.put("attributes", admin.get("/api/v1/items/" + itemId).at("item.attributes"));
        return item;
    }

    private String shift(LocalDate date) {
        Map<String, Object> body = new HashMap<>();
        body.put("assetId", rig);
        body.put("date", date.toString());
        body.put("shiftCode", "day");
        body.put("crew", List.of(Map.of("personnelId", drillerPerson, "lead", true)));
        Response shift = admin.post("/api/v1/projects/" + project + "/shifts", body);
        assertThat(shift.status()).isEqualTo(201);
        return shift.str("id");
    }

    private void closeChecklist(String shiftId) {
        Map<?, ?> checklist = ((List<?>) admin.get("/api/v1/shifts/" + shiftId).at("tasks")).stream()
                .<Map<?, ?>>map(t -> (Map<?, ?>) t).filter(t -> "shift_checklist".equals(t.get("typeCode")))
                .findFirst().orElseThrow();
        Response task = admin.get("/api/v1/tasks/" + checklist.get("id"));
        admin.post("/api/v1/tasks/" + checklist.get("id") + "/status", Map.of("status", "passed", "version", task.at("version")));
    }

    private Map<String, Object> body(List<Map<String, Object>> times, List<Map<String, Object>> items, Object version) {
        Map<String, Object> body = new HashMap<>();
        body.put("times", new ArrayList<>(times));
        body.put("quantities", List.of());
        body.put("consumables", List.of());
        body.put("meters", List.of());
        body.put("items", items);
        body.put("version", version);
        return body;
    }

    private Map<String, Object> time(int start, int end, String code, String task) {
        Map<String, Object> time = new HashMap<>();
        time.put("startMinute", start);
        time.put("endMinute", end);
        time.put("activityCodeId", codes.get(code));
        time.put("taskId", task);
        return time;
    }

    private String typeId(String path, String code) {
        return admin.get(path).list().stream().<Map<?, ?>>map(t -> (Map<?, ?>) t)
                .filter(t -> code.equals(t.get("code"))).findFirst().orElseThrow().get("id").toString();
    }

    private static double num(Object value) {
        return value == null ? Double.NaN : ((Number) value).doubleValue();
    }

    private static String report(String shiftId) {
        return "/api/v1/shifts/" + shiftId + "/report";
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneOffset.UTC);
    }
}
