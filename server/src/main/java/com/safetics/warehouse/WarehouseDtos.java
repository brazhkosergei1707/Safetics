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

    /** Залишок позиції на складі (сума рухів). */
    public record BalanceView(
            @NotNull UUID warehouseId,
            @NotNull String warehouseName,
            @NotNull boolean central,
            String projectCode,
            @NotNull UUID itemId,
            @NotNull String itemCode,
            @NotNull Map<String, String> itemName,
            @NotNull String unit,
            @NotNull BigDecimal quantity) {
    }

    /**
     * Рух: quantity + надходження / сторно, − витрата. kind: receipt — надходження, report — витрати змінного
     * рапорту (shift…), task — витрати задачі, inventory — коригування інвентаризацією. reversal — сторно
     * (рапорт повернули в чернетку, задачу перевідкрили або змінили склад).
     */
    public record MovementView(
            @NotNull UUID id,
            @NotNull LocalDate happenedOn,
            @NotNull @Schema(allowableValues = {"receipt", "report", "task", "inventory"}) String kind,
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
            @NotNull OffsetDateTime createdAt) {
    }

    public record ReceiptLine(
            @NotNull UUID itemId,
            @NotNull BigDecimal quantity,
            String comment) {
    }

    /** Надходження на склад: дата, номер документа (накладна), рядки «позиція — кількість». */
    public record ReceiptRequest(
            @NotNull UUID warehouseId,
            @NotNull LocalDate date,
            String document,
            String comment,
            @NotEmpty @Valid List<ReceiptLine> lines) {
    }

    /** Інвентаризація позиції: фактичний залишок → коригування на різницю з причиною. */
    public record InventoryRequest(
            @NotNull UUID warehouseId,
            @NotNull LocalDate date,
            @NotNull UUID itemId,
            @NotNull BigDecimal actualQuantity,
            @NotBlank String reason) {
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
}
