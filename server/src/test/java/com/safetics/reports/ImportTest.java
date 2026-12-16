package com.safetics.reports;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.safetics.AbstractIntegrationTest;
import com.safetics.TestApi;
import com.safetics.TestApi.Response;
import com.safetics.core.export.TableExport;
import com.safetics.core.export.TableImport;

/**
 * Імпорт з Excel / CSV: шаблон позицій витрат (прихований аркуш списків), перевірка й запис позицій за кодом
 * (створення, оновлення, помилки рядків, дубль), XLSX туди й назад, рядки надходження з файлу.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ImportTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "import-test-password";

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    TestApi admin;
    TestApi worker;

    @BeforeAll
    void setUp() {
        UUID company = addCompany("Import Co");
        String hash = passwordEncoder.encode(PASSWORD);
        addMember(company, "+380679999101", hash, "admin");
        addMember(company, "+380679999102", hash, "worker");
        admin = TestApi.loggedIn(port, "+380679999101", PASSWORD);
        worker = TestApi.loggedIn(port, "+380679999102", PASSWORD);
        admin.post("/api/v1/asset-types/install-template", Map.of("templateKey", "exploration-drilling"));
    }

    @Test
    void itemsTemplateAndImport() throws Exception {
        TestApi.Raw template = admin.raw("/api/v1/consumable-items/import-template?lang=uk");
        assertThat(template.status()).isEqualTo(200);
        assertThat(entries(template.body())).contains("xl/worksheets/sheet1.xml", "xl/worksheets/sheet2.xml");
        TableImport.Sheet sheet = TableImport.read(template.body(), "items.xlsx");
        assertThat(sheet.header()).containsExactly("Код", "Назва", "Одиниця", "Коди операцій", "Серійний облік", "Паливо");
        assertThat(sheet.rows().stream().map(r -> r.getFirst()).toList()).contains("diesel");

        String csv = """
                Код;Назва;Одиниця;Коди операцій;Серійний облік
                BENT_IMP;Бентоніт;мішок;DRL;ні
                bad code;X;;XYZ;може
                bent_imp;Дубль;кг;;ні
                """;
        Response check = admin.upload("/api/v1/consumable-items/import?dryRun=true", "items.csv", csv.getBytes(StandardCharsets.UTF_8));
        assertThat(check.status()).as(check.toString()).isEqualTo(200);
        assertThat(check.at("created")).isEqualTo(1);
        assertThat(check.at("failed")).isEqualTo(2);
        assertThat(check.at("applied")).isEqualTo(false);
        Map<?, ?> bad = (Map<?, ?>) ((List<?>) check.at("rows")).get(1);
        assertThat(bad.get("row")).isEqualTo(3);
        assertThat(((Map<?, ?>) bad.get("errors")).keySet().stream().map(Object::toString).toList())
                .contains("code", "unit", "activityCodes", "serialTracked");
        assertThat(bad.get("detail")).isEqualTo("XYZ");
        assertThat(((Map<?, ?>) ((Map<?, ?>) ((List<?>) check.at("rows")).get(2)).get("errors")).get("code")).isEqualTo("duplicate");
        assertThat(item("bent_imp")).as("перевірка нічого не пише").isNull();

        Response applied = admin.upload("/api/v1/consumable-items/import?dryRun=false", "items.csv", csv.getBytes(StandardCharsets.UTF_8));
        assertThat(applied.at("applied")).isEqualTo(true);
        Map<?, ?> bent = item("bent_imp");
        assertThat(bent).isNotNull();
        assertThat(bent.get("unit")).isEqualTo("мішок");
        assertThat((List<?>) bent.get("activityCodeIds")).hasSize(1);

        // XLSX: нова назва — оновлення; те саме — без змін
        List<List<Object>> rows = new ArrayList<>();
        rows.add(List.of("bent_imp", "Бентоніт натрієвий", "мішок", "DRL", "ні"));
        byte[] xlsx = TableExport.xlsx(new TableExport.Table(sheet.header(), rows), "Позиції");
        Response updated = admin.upload("/api/v1/consumable-items/import?dryRun=false", "items.xlsx", xlsx);
        assertThat(updated.at("updated")).as(updated.toString()).isEqualTo(1);
        assertThat(((Map<?, ?>) item("bent_imp").get("name")).get("uk")).isEqualTo("Бентоніт натрієвий");
        assertThat(admin.upload("/api/v1/consumable-items/import?dryRun=true", "items.xlsx", xlsx).at("unchanged")).isEqualTo(1);

        assertThat(admin.upload("/api/v1/consumable-items/import", "items.csv", "A;B\n1;2\n".getBytes(StandardCharsets.UTF_8))
                .field("file")).isEqualTo("missing_columns");
        assertThat(worker.upload("/api/v1/consumable-items/import", "items.csv", csv.getBytes(StandardCharsets.UTF_8)).status())
                .isEqualTo(403);
    }

    @Test
    void receiptFromFile() throws Exception {
        admin.post("/api/v1/consumable-items", Map.of("code", "core_box", "name", Map.of("uk", "Ящик для керна"), "unit", "шт"));
        TestApi.Raw template = admin.raw("/api/v1/stock/receipts/template?lang=uk");
        assertThat(template.status()).isEqualTo(200);
        assertThat(TableImport.read(template.body(), "r.xlsx").header()).containsExactly("Позиція", "Кількість", "Коментар", "Серійні номери");

        String csv = """
                Позиція;Кількість;Коментар
                Ящик для керна (core_box);10;перша партія
                diesel;"2,5";
                Невідома;1;
                core_box;-1;
                """;
        Response parsed = admin.upload("/api/v1/stock/receipts/parse", "receipt.csv", csv.getBytes(StandardCharsets.UTF_8));
        assertThat(parsed.status()).as(parsed.toString()).isEqualTo(200);
        List<?> lines = (List<?>) parsed.at("lines");
        assertThat(lines).hasSize(2);
        assertThat(new BigDecimal(((Map<?, ?>) lines.get(1)).get("quantity").toString())).isEqualByComparingTo("2.5");
        assertThat(((Map<?, ?>) lines.getFirst()).get("comment")).isEqualTo("перша партія");
        List<?> errors = (List<?>) parsed.at("errors");
        assertThat(errors.toString()).contains("row=4", "not_found", "row=5", "too_small");
    }

    private Map<?, ?> item(String code) {
        return admin.get("/api/v1/consumable-items").list().stream().<Map<?, ?>>map(i -> (Map<?, ?>) i)
                .filter(i -> code.equals(i.get("code"))).findFirst().orElse(null);
    }

    private static List<String> entries(byte[] zip) throws Exception {
        List<String> names = new ArrayList<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                names.add(entry.getName());
            }
        }
        return names;
    }
}
