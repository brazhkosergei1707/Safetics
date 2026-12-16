package com.safetics.warehouse;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import io.swagger.v3.oas.annotations.media.Schema;

/** Склад: склади, залишки позицій витрат, рухи (надходження, списання з рапорту й задачі, інвентаризація). */
public final class WarehouseDtos {

    private WarehouseDtos() {
    }

    /**
     * central — центральний склад компанії (один, без проєкту). Склад проєкту можна прив'язати до обладнання
     * (assetId): витрати рапортів цього обладнання списуються з нього. isDefault — основний склад проєкту.
     */
    public record WarehouseView(
            @NotNull UUID id,
            @NotNull String name,
            UUID projectId,
            String projectCode,
            UUID assetId,
            String assetCode,
            @NotNull boolean central,
            @NotNull boolean isDefault,
            @NotNull boolean archived) {
    }

    /** projectId — для нового складу обов'язковий (центральний створюється сам); у наявного не змінюється. */
    public record WarehouseRequest(
            @NotBlank String name,
            UUID projectId,
            UUID assetId,
            Boolean isDefault) {
    }

    /** Залишок позиції на складі (сума рухів); власник — замовник (давальницьке) або компанія (порожньо). */
    public record BalanceView(
            @NotNull UUID warehouseId,
            @NotNull String warehouseName,
            @NotNull boolean central,
            String projectCode,
            @NotNull UUID itemId,
            @NotNull String itemCode,
            @NotNull Map<String, String> itemName,
            @NotNull String unit,
            @NotNull BigDecimal quantity,
            @NotNull BigDecimal inTransit,
            UUID ownerCustomerId,
            String ownerName) {
    }

    /**
     * Рух: quantity + надходження / сторно, − витрата. kind: receipt — надходження, report — витрати змінного
     * рапорту (shift…), task — витрати задачі, inventory — коригування інвентаризацією. reversal — сторно
     * (рапорт повернули в чернетку, задачу перевідкрили або змінили склад).
     */
    public record MovementView(
            @NotNull UUID id,
            @NotNull LocalDate happenedOn,
            @NotNull @Schema(allowableValues = {"receipt", "report", "task", "inventory", "transfer_out", "transfer_in"}) String kind,
            @NotNull UUID warehouseId,
            @NotNull String warehouseName,
            @NotNull UUID itemId,
            @NotNull String itemCode,
            @NotNull Map<String, String> itemName,
            @NotNull String unit,
            @NotNull BigDecimal quantity,
            String document,
            String comment,
            @NotNull boolean reversal,
            UUID shiftId,
            LocalDate shiftDate,
            String shiftName,
            String assetCode,
            String projectCode,
            UUID taskId,
            Long taskNumber,
            String taskTitle,
            String createdByName,
            @NotNull OffsetDateTime createdAt,
            UUID transferId,
            Integer transferNumber,
            Integer requestNumber,
            UUID ownerCustomerId,
            String ownerName) {
    }

    public record ReceiptLine(
            @NotNull UUID itemId,
            @NotNull BigDecimal quantity,
            String comment) {
    }

    /** Надходження на склад: дата, номер документа (накладна), рядки «позиція — кількість»; requestId — за заявкою. */
    public record ReceiptRequest(
            @NotNull UUID warehouseId,
            @NotNull LocalDate date,
            String document,
            String comment,
            @NotEmpty @Valid List<ReceiptLine> lines,
            UUID requestId,
            UUID ownerCustomerId) {
    }

    /** Інвентаризація позиції: фактичний залишок → коригування на різницю з причиною. */
    public record InventoryRequest(
            @NotNull UUID warehouseId,
            @NotNull LocalDate date,
            @NotNull UUID itemId,
            @NotNull BigDecimal actualQuantity,
            @NotBlank String reason,
            UUID ownerCustomerId) {
    }

    /** before — залишок до, difference — коригування (0 — руху не створено). */
    public record InventoryResult(
            @NotNull BigDecimal before,
            @NotNull BigDecimal actual,
            @NotNull BigDecimal difference) {
    }

    /** Рядок надходження з файлу: row — номер рядка у файлі. */
    public record ReceiptFileLine(
            @NotNull int row,
            @NotNull UUID itemId,
            @NotNull BigDecimal quantity,
            String comment) {
    }

    /** Помилка рядка файлу: field — item / quantity, code — not_found / ambiguous / required / too_small / invalid_number. */
    public record ReceiptFileError(
            @NotNull int row,
            @NotNull String field,
            @NotNull String code,
            String value) {
    }

    /** Розпізнані рядки надходження (у форму) і помилки (не потрапляють у надходження). */
    public record ReceiptFileResult(
            @NotNull List<ReceiptFileLine> lines,
            @NotNull List<ReceiptFileError> errors) {
    }

    // ---------------------------------------------------------------- переміщення

    public record TransferLineView(
            @NotNull UUID itemId,
            @NotNull String itemCode,
            @NotNull Map<String, String> itemName,
            @NotNull String unit,
            @NotNull BigDecimal quantity,
            BigDecimal received,
            String reason) {
    }

    /** status: sent — в дорозі, received — отримано, cancelled — скасовано. */
    public record TransferView(
            @NotNull UUID id,
            @NotNull int number,
            @NotNull UUID fromWarehouseId,
            @NotNull String fromWarehouseName,
            @NotNull UUID toWarehouseId,
            @NotNull String toWarehouseName,
            @NotNull @Schema(allowableValues = {"sent", "received", "cancelled"}) String status,
            @NotNull LocalDate sentOn,
            LocalDate expectedOn,
            LocalDate receivedOn,
            String comment,
            UUID requestId,
            Integer requestNumber,
            UUID discrepancyTaskId,
            Long discrepancyTaskNumber,
            String createdByName,
            String receivedByName,
            @NotNull List<TransferLineView> lines,
            UUID ownerCustomerId,
            String ownerName) {
    }

    public record TransferLine(
            @NotNull UUID itemId,
            @NotNull BigDecimal quantity) {
    }

    public record TransferRequest(
            @NotNull UUID fromWarehouseId,
            @NotNull UUID toWarehouseId,
            @NotNull LocalDate sentOn,
            LocalDate expectedOn,
            String comment,
            UUID requestId,
            @NotEmpty @Valid List<TransferLine> lines,
            UUID ownerCustomerId) {
    }

    /** Отримано по позиції; reason — обов'язкова, коли отримано не стільки, скільки відправлено. */
    public record ReceiveLine(
            @NotNull UUID itemId,
            @NotNull BigDecimal received,
            String reason) {
    }

    public record ReceiveRequest(
            @NotNull LocalDate receivedOn,
            @NotEmpty @Valid List<ReceiveLine> lines) {
    }

    // ---------------------------------------------------------------- заявки

    public record SupplyLineView(
            @NotNull UUID itemId,
            @NotNull String itemCode,
            @NotNull Map<String, String> itemName,
            @NotNull String unit,
            @NotNull BigDecimal quantity,
            @NotNull BigDecimal received) {
    }

    /** status: created — створено, in_progress — в роботі, partial — частково виконано, done — виконано, cancelled. */
    public record SupplyRequestView(
            @NotNull UUID id,
            @NotNull int number,
            @NotNull UUID warehouseId,
            @NotNull String warehouseName,
            String projectCode,
            LocalDate neededBy,
            @NotNull @Schema(allowableValues = {"created", "in_progress", "partial", "done", "cancelled"}) String status,
            String comment,
            String createdByName,
            @NotNull OffsetDateTime createdAt,
            @NotNull List<SupplyLineView> lines) {
    }

    public record SupplyLine(
            @NotNull UUID itemId,
            @NotNull BigDecimal quantity) {
    }

    public record SupplyRequestCreate(
            @NotNull UUID warehouseId,
            LocalDate neededBy,
            String comment,
            @NotEmpty @Valid List<SupplyLine> lines) {
    }

    // ---------------------------------------------------------------- прогноз

    /**
     * Прогноз пари склад × позиція: dailyUse — середня витрата за добу (рапорти й задачі за days днів), daysLeft —
     * (залишок + в дорозі) / витрата (порожньо — витрати немає), runOutOn — дата, коли закінчиться. status: critical —
     * днів менше за термін поставки; warning — менше, ніж термін + страховий запас, або нижче мінімального залишку;
     * ok. recommended — скільки замовити: витрата × (термін + страховий запас) − наявне, не менше мінімуму.
     */
    public record ForecastRow(
            @NotNull UUID warehouseId,
            @NotNull String warehouseName,
            @NotNull boolean central,
            String projectCode,
            @NotNull UUID itemId,
            @NotNull String itemCode,
            @NotNull Map<String, String> itemName,
            @NotNull String unit,
            @NotNull BigDecimal onHand,
            @NotNull BigDecimal inTransit,
            @NotNull BigDecimal dailyUse,
            BigDecimal daysLeft,
            LocalDate runOutOn,
            Integer leadDays,
            Integer safetyDays,
            BigDecimal minQuantity,
            @NotNull boolean ownPolicy,
            @NotNull @Schema(allowableValues = {"ok", "warning", "critical"}) String status,
            BigDecimal recommended) {
    }

    /** Налаштування позиції: warehouseId порожній — для всіх складів компанії; усі значення порожні — прибрати. */
    public record StockPolicyRequest(
            UUID warehouseId,
            @NotNull UUID itemId,
            Integer leadDays,
            Integer safetyDays,
            BigDecimal minQuantity) {
    }

    public record StockPolicyView(
            UUID warehouseId,
            @NotNull UUID itemId,
            Integer leadDays,
            Integer safetyDays,
            BigDecimal minQuantity) {
    }
}
