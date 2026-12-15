package com.safetics.reports;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.safetics.reports.SummaryDtos.CodeMinutes;
import com.safetics.reports.SummaryDtos.UnitQuantity;
import com.safetics.reports.SummaryDtos.VolumeBreakdown;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/** Звіт «За типами послуг»: рядок — тип послуги (або замовник × тип), обсяг в одиниці типу. */
public final class ServiceTypeReportDtos {

    private ServiceTypeReportDtos() {
    }

    /**
     * Тип послуги за період. volume — в одиниці типу: м / м² / га / л / м³ / шт — з рядків рапорту;
     * order — послуги, завершені в періоді; h — години рядків на задачах послуг; без одиниці — порожньо.
     * otherVolumes — обсяги кодів іншої розмірності на цих послугах (в одиниці коду). productivity — обсяг за
     * годину рядків з обсягом; для order — годин на одне завершене замовлення. Портал: без неоплачуваних годин.
     */
    public record ServiceTypeRow(
            @NotNull UUID serviceTypeId,
            @NotNull String serviceTypeCode,
            @NotNull Map<String, String> serviceTypeName,
            @Schema(allowableValues = {"m", "m2", "ha", "l", "m3", "gal", "pcs", "order", "h"}) String unit,
            UUID customerId,
            String customerName,
            BigDecimal volume,
            @NotNull List<UnitQuantity> otherVolumes,
            @NotNull long billableMinutes,
            @NotNull long nonBillableMinutes,
            BigDecimal productivity,
            @NotNull long servicesWorked,
            @NotNull long servicesCompleted,
            @NotNull List<CodeMinutes> codes,
            @NotNull List<VolumeBreakdown> breakdown) {
    }

    public record ServiceTypeReportView(
            @NotNull LocalDate from,
            @NotNull LocalDate to,
            @NotNull boolean includeDrafts,
            @NotNull boolean byCustomer,
            @NotNull List<ServiceTypeRow> rows) {
    }
}
