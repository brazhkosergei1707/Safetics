package com.safetics.items;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.springframework.stereotype.Service;

import com.safetics.assets.FieldDefinition;
import com.safetics.assets.StatusDefinition;
import com.safetics.items.ItemDtos.ItemTypeView;
import com.safetics.items.ItemDtos.ItemView;

import tools.jackson.databind.json.JsonMapper;

/**
 * Експорт реєстру елементів: CSV (UTF-8 з BOM, «;»), XLSX (один аркуш, без сторонніх бібліотек) і GeoJSON
 * (лише елементи з координатами; основа експорту для IMSMA). Значення довідників — шлях «Категорія / Модель».
 */
@Service
public class ItemExport {

    public record File(String name, String contentType, byte[] content) {
    }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final ItemTypeService types;
    private final LookupService lookups;
    private final JsonMapper json;

    public ItemExport(ItemTypeService types, LookupService lookups, JsonMapper json) {
        this.types = types;
        this.lookups = lookups;
        this.json = json;
    }

    public File export(List<ItemView> items, String format, String lang) {
        Table table = table(items, lang);
        return switch (format) {
            case "xlsx" -> new File("safetics-items.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", xlsx(table));
            case "geojson" -> new File("safetics-items.geojson", "application/geo+json", geoJson(items, table));
            default -> new File("safetics-items.csv", "text/csv; charset=utf-8", csv(table));
        };
    }

    /** Заголовок і рядки; рядок — значення в порядку колонок (String або BigDecimal). */
    private record Table(List<String> header, List<List<Object>> rows, List<Map<String, Object>> properties) {
    }

    private Table table(List<ItemView> items, String lang) {
        Map<UUID, ItemTypeView> typeById = new LinkedHashMap<>();
        for (ItemTypeView type : types.list(true)) {
            typeById.put(type.id(), type);
        }
        // Поля всіх типів у вибірці: ключ → назва (перша зустрінута)
        Map<String, FieldDefinition> fields = new LinkedHashMap<>();
        for (ItemView item : items) {
            ItemTypeView type = typeById.get(item.typeId());
            if (type != null) {
                type.fields().forEach(f -> fields.putIfAbsent(f.key(), f));
            }
        }
        Map<String, String> paths = lookups.paths(lang);
        List<String> header = new ArrayList<>(List.of("number", "type", "status", "project", "service", "found_at",
                "found_by", "equipment", "latitude", "longitude"));
        fields.values().forEach(f -> header.add(LookupService.label(f.label(), lang)));
        List<List<Object>> rows = new ArrayList<>();
        List<Map<String, Object>> properties = new ArrayList<>();
        for (ItemView item : items) {
            ItemTypeView type = typeById.get(item.typeId());
            String status = type == null ? item.status() : type.statuses().stream()
                    .filter(s -> s.code().equals(item.status())).map(StatusDefinition::label)
                    .map(l -> LookupService.label(l, lang)).findFirst().orElse(item.status());
            List<Object> row = new ArrayList<>();
            row.add(item.number());
            row.add(LookupService.label(item.typeName(), lang));
            row.add(status);
            row.add(item.projectCode());
            row.add(nvl(item.serviceCode()));
            row.add(item.foundAt().format(TIME));
            row.add(nvl(item.foundByName()));
            row.add(nvl(item.assetCode()));
            row.add(item.latitude() == null ? "" : item.latitude());
            row.add(item.longitude() == null ? "" : item.longitude());
            Map<String, Object> props = new LinkedHashMap<>();
            for (int c = 0; c < 8; c++) {
                props.put(header.get(c), row.get(c));
            }
            for (FieldDefinition field : fields.values()) {
                Object value = item.attributes().get(field.key());
                Object cell;
                if (value == null) {
                    cell = "";
                } else if (FieldDefinition.LOOKUP.equals(field.type())) {
                    cell = paths.getOrDefault(value.toString(), value.toString());
                } else if (value instanceof Number) {
                    cell = new BigDecimal(value.toString());
                } else if (value instanceof Boolean b) {
                    cell = b ? "+" : "-";
                } else {
                    cell = value.toString();
                }
                row.add(cell);
                props.put(field.key(), cell);
            }
            rows.add(row);
            properties.add(props);
        }
        return new Table(header, rows, properties);
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }

    private static byte[] csv(Table table) {
        StringBuilder out = new StringBuilder("﻿");
        appendCsv(out, new ArrayList<>(table.header()));
        for (List<Object> row : table.rows()) {
            appendCsv(out, row);
        }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void appendCsv(StringBuilder out, List<?> row) {
        for (int i = 0; i < row.size(); i++) {
            if (i > 0) {
                out.append(';');
            }
            Object cell = row.get(i);
            String text = cell instanceof BigDecimal d ? d.toPlainString() : String.valueOf(cell);
            out.append('"').append(text.replace("\"", "\"\"")).append('"');
        }
        out.append("\r\n");
    }

    private byte[] geoJson(List<ItemView> items, Table table) {
        List<Map<String, Object>> features = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            ItemView item = items.get(i);
            if (item.latitude() == null || item.longitude() == null) {
                continue;
            }
            Map<String, Object> geometry = new LinkedHashMap<>();
            geometry.put("type", "Point");
            geometry.put("coordinates", List.of(item.longitude(), item.latitude()));
            Map<String, Object> feature = new LinkedHashMap<>();
            feature.put("type", "Feature");
            feature.put("id", item.id().toString());
            feature.put("geometry", geometry);
            feature.put("properties", table.properties().get(i));
            features.add(feature);
        }
        Map<String, Object> collection = new LinkedHashMap<>();
        collection.put("type", "FeatureCollection");
        collection.put("features", features);
        return json.writeValueAsString(collection).getBytes(StandardCharsets.UTF_8);
    }

    /** Мінімальний XLSX: один аркуш, рядки — inline-рядки, числа — числа. */
    static byte[] xlsx(Table table) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            entry(zip, "[Content_Types].xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                    <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                    <Default Extension="xml" ContentType="application/xml"/>
                    <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
                    <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                    </Types>""");
            entry(zip, "_rels/.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                    </Relationships>""");
            entry(zip, "xl/workbook.xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                    <sheets><sheet name="Items" sheetId="1" r:id="rId1"/></sheets>
                    </workbook>""");
            entry(zip, "xl/_rels/workbook.xml.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                    </Relationships>""");
            StringBuilder sheet = new StringBuilder("""
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""");
            List<List<Object>> all = new ArrayList<>();
            all.add(new ArrayList<>(table.header()));
            all.addAll(table.rows());
            for (int r = 0; r < all.size(); r++) {
                sheet.append("<row r=\"").append(r + 1).append("\">");
                List<Object> row = all.get(r);
                for (int c = 0; c < row.size(); c++) {
                    String ref = column(c) + (r + 1);
                    Object cell = row.get(c);
                    if (cell instanceof BigDecimal number) {
                        sheet.append("<c r=\"").append(ref).append("\"><v>").append(number.toPlainString()).append("</v></c>");
                    } else {
                        sheet.append("<c r=\"").append(ref).append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                                .append(escape(String.valueOf(cell))).append("</t></is></c>");
                    }
                }
                sheet.append("</row>");
            }
            sheet.append("</sheetData></worksheet>");
            entry(zip, "xl/worksheets/sheet1.xml", sheet.toString());
        } catch (IOException e) {
            throw new IllegalStateException("Cannot build xlsx", e);
        }
        return bytes.toByteArray();
    }

    private static void entry(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    static String column(int index) {
        StringBuilder name = new StringBuilder();
        int n = index + 1;
        while (n > 0) {
            int rem = (n - 1) % 26;
            name.insert(0, (char) ('A' + rem));
            n = (n - 1) / 26;
        }
        return name.toString();
    }

    private static String escape(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (char ch : text.toCharArray()) {
            switch (ch) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                default -> {
                    // Керувальні символи XML не дозволяє
                    if (ch >= 0x20 || ch == '\t' || ch == '\n' || ch == '\r') {
                        out.append(ch);
                    }
                }
            }
        }
        return out.toString();
    }
}
