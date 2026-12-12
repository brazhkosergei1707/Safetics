package com.safetics.reports;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Одиниці обсягу робіт. Обсяг у рядку журналу вводиться в одиниці коду операції, зберігається в базовій
 * одиниці розмірності (м, м², л, шт), у звітах — в одиниці типу послуги.
 *
 * <ul>
 *   <li>довжина: m</li>
 *   <li>площа: m2, ha (= 10 000 м²)</li>
 *   <li>об'єм: l, m3 (= 1000 л), gal (галон США = 3,785411784 л)</li>
 *   <li>штуки: pcs</li>
 * </ul>
 * Одиниці типу послуги order і h розмірності не мають: обсяги з рядків у них не перераховуються.
 */
public final class Units {

    /** Одиниці коду операції (введення в рядку). */
    public static final List<String> CODE_UNITS = List.of("m", "m2", "ha", "l", "m3", "gal", "pcs");
    /** Одиниці типу послуги (звітів). */
    public static final List<String> SERVICE_UNITS = List.of("m", "m2", "ha", "l", "m3", "gal", "pcs", "order", "h");

    private static final Map<String, String> DIMENSION = Map.of("m", "length", "m2", "area", "ha", "area", "l", "volume",
            "m3", "volume", "gal", "volume", "pcs", "count");
    private static final Map<String, String> BASE = Map.of("length", "m", "area", "m2", "volume", "l", "count", "pcs");
    private static final Map<String, BigDecimal> FACTOR = Map.of("m", BigDecimal.ONE, "m2", BigDecimal.ONE,
            "ha", BigDecimal.valueOf(10_000), "l", BigDecimal.ONE, "m3", BigDecimal.valueOf(1000),
            "gal", new BigDecimal("3.785411784"), "pcs", BigDecimal.ONE);
    private static final int SCALE = 3;

    private Units() {
    }

    /** length / area / volume / count; порожньо для order, h і невідомих одиниць. */
    public static Optional<String> dimension(String unit) {
        return Optional.ofNullable(unit == null ? null : DIMENSION.get(unit));
    }

    public static boolean sameDimension(String a, String b) {
        return dimension(a).isPresent() && dimension(a).equals(dimension(b));
    }

    /** Значення в одиниці unit → базова одиниця; без розмірності — як є. */
    public static BigDecimal toBase(String unit, BigDecimal value) {
        BigDecimal factor = unit == null ? null : FACTOR.get(unit);
        return value == null || factor == null ? value : value.multiply(factor);
    }

    /** Базова одиниця → unit (3 знаки після коми); без розмірності — як є. */
    public static BigDecimal fromBase(String unit, BigDecimal value) {
        if (value == null) {
            return null;
        }
        BigDecimal factor = unit == null ? null : FACTOR.get(unit);
        return factor == null ? value.setScale(SCALE, RoundingMode.HALF_UP) : value.divide(factor, SCALE, RoundingMode.HALF_UP);
    }

    /** Без зайвих нулів і без експоненти: 1.700 → 1.7, 10000.000 → 10000. */
    public static BigDecimal plain(BigDecimal value) {
        if (value == null) {
            return null;
        }
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }

    /**
     * Одиниця звіту для обсягу коду codeUnit на послузі з одиницею типу serviceUnit: одиниця типу, якщо
     * розмірність та сама, інакше — базова одиниця розмірності коду.
     */
    public static String reportUnit(String serviceUnit, String codeUnit) {
        if (sameDimension(serviceUnit, codeUnit)) {
            return serviceUnit;
        }
        return dimension(codeUnit).map(BASE::get).orElse(codeUnit);
    }
}
