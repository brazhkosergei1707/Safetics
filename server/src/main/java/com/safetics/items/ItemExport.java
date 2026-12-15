package com.safetics.items;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.safetics.assets.FieldDefinition;
import com.safetics.core.export.TableExport;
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
        TableExport.Table plain = new TableExport.Table(table.header(), table.rows());
        return switch (format) {
            case "xlsx" -> new File("safetics-items.xlsx", TableExport.XLSX, TableExport.xlsx(plain, "Items"));
            case "geojson" -> new File("safetics-items.geojson", "application/geo+json", geoJson(items, table));
            default -> new File("safetics-items.csv", TableExport.CSV, TableExport.csv(plain));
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

}
