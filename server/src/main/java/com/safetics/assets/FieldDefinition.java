package com.safetics.assets;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Поле типу об'єкта: «Проєктна глибина, м, число ≥ 0».
 *
 * @param key      ключ в attributes: латиниця, цифри, _ (plannedDepth)
 * @param label    назва за мовами: {"en": "Planned depth", "uk": "Проєктна глибина"}
 * @param type     тип значення
 * @param unit     одиниця для показу (m, °, h, km) або null
 * @param required чи обов'язкове
 * @param min      мінімум для number/integer
 * @param max      максимум для number/integer
 * @param options  варіанти для enum (NQ, HQ, PQ)
 * @param lookup   код довідника компанії для типу lookup (значення — id значення довідника)
 */
public record FieldDefinition(
        @NotBlank String key,
        @NotNull Map<String, String> label,
        @NotBlank @Schema(allowableValues = {"string", "text", "number", "integer", "boolean", "date", "enum", "lookup"})
        String type,
        String unit,
        Boolean required,
        BigDecimal min,
        BigDecimal max,
        List<String> options,
        String lookup) {

    /** Типи полів обладнання, послуг, задач і рядків журналу. */
    public static final List<String> TYPES = List.of("string", "text", "number", "integer", "boolean", "date", "enum");
    /** Тип «довідник» — поки лише в типах елементів. */
    public static final String LOOKUP = "lookup";

    public FieldDefinition(String key, Map<String, String> label, String type, String unit, Boolean required,
                           BigDecimal min, BigDecimal max, List<String> options) {
        this(key, label, type, unit, required, min, max, options, null);
    }

    public boolean isRequired() {
        return Boolean.TRUE.equals(required);
    }
}
