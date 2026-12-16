package com.safetics.warehouse;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.constraints.NotNull;

/** Контроль палива: норми л/мотогодину й звіт «норма / факт» за рапортами. */
public final class FuelDtos {

    private FuelDtos() {
    }

    /** Норма на тип обладнання (assetTypeId) або одиницю (assetId) — рівно одне з двох. */
    public record FuelNormView(
            @NotNull UUID id,
            UUID assetTypeId,
            Map<String, String> assetTypeName,
            UUID assetId,
            String assetCode,
            String assetName,
            @NotNull BigDecimal litersPerHour,
            @NotNull BigDecimal tolerancePct) {
    }

    /** tolerancePct порожній — 15 %. */
    public record FuelNormRequest(
            UUID assetTypeId,
            UUID assetId,
            @NotNull BigDecimal litersPerHour,
            BigDecimal tolerancePct) {
    }

    /**
     * Рядок звіту — поданий рапорт. engineHours — мотогодини основного обладнання зміни; expected — Σ мотогодин
     * лічильників × норма (порожньо — немає норми чи лічильників); fact — списане паливо; deviation — факт − норма;
     * exceeded — |відхилення, %| більше допуску.
     */
    public record FuelRow(
            @NotNull UUID reportId,
            @NotNull UUID shiftId,
            @NotNull LocalDate shiftDate,
            @NotNull String shiftName,
            @NotNull UUID projectId,
            @NotNull String projectCode,
            @NotNull UUID assetId,
            @NotNull String assetCode,
            String assetName,
            BigDecimal engineHours,
            BigDecimal expected,
            @NotNull BigDecimal fact,
            BigDecimal deviation,
            BigDecimal deviationPct,
            @NotNull BigDecimal tolerancePct,
            @NotNull boolean exceeded) {
    }
}
