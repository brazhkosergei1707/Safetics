package com.safetics.items;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import com.safetics.assets.FieldDefinition;
import com.safetics.assets.StatusDefinition;

import io.swagger.v3.oas.annotations.media.Schema;

/** Елементи (знахідки, зразки, проби), їх типи й довідники. Поля без @NotNull можуть бути null. */
public final class ItemDtos {

    private ItemDtos() {
    }

    // ---------------------------------------------------------------- довідники

    /** Значення довідника; parentId — батьківське (категорія для моделі). Неактивне — лише в збережених даних. */
    public record LookupValueView(
            @NotNull UUID id,
            UUID parentId,
            @NotNull String code,
            @NotNull Map<String, String> label,
            @NotNull int sortOrder,
            @NotNull boolean active) {
    }

    public record LookupListView(
            @NotNull UUID id,
            @NotNull String code,
            @NotNull Map<String, String> name,
            String templateKey,
            @NotNull List<LookupValueView> values) {
    }

    /** code після створення не змінюється. */
    public record LookupListRequest(
            @NotBlank String code,
            @NotNull Map<String, String> name) {
    }

    /** Нове значення: parentId і code задаються при створенні; при зміні — label, sortOrder, active. */
    public record LookupValueRequest(
            UUID parentId,
            @NotBlank String code,
            @NotNull Map<String, String> label,
            Integer sortOrder,
            Boolean active) {
    }

    // ---------------------------------------------------------------- типи

    /**
     * Тип елемента: поля (зокрема «довідник»), статуси в порядку (перший — за замовчуванням), префікс
     * номера (S → S-001 у межах послуги), прапорці. requiresPhoto поки лише зберігається.
     */
    public record ItemTypeView(
            @NotNull UUID id,
            @NotNull String code,
            @NotNull Map<String, String> name,
            @NotNull String numberPrefix,
            @NotNull List<FieldDefinition> fields,
            @NotNull List<StatusDefinition> statuses,
            @NotNull boolean requiresCoordinates,
            @NotNull boolean requiresPhoto,
            @NotNull boolean clientVisible,
            @NotNull int sortOrder,
            String templateKey,
            @NotNull boolean archived) {
    }

    /** code після створення не змінюється; статус, що вже є в елементах, прибрати не можна. */
    public record ItemTypeRequest(
            @NotBlank String code,
            @NotNull Map<String, String> name,
            @NotBlank String numberPrefix,
            @NotNull @Valid List<FieldDefinition> fields,
            @NotNull @Valid List<StatusDefinition> statuses,
            Boolean requiresCoordinates,
            Boolean requiresPhoto,
            Boolean clientVisible,
            Integer sortOrder) {
    }

    // ---------------------------------------------------------------- елементи

    /**
     * source: report — з рапорту, task — із задачі, service — з картки послуги, card — з картки елемента.
     * locked — дані створення (тип, номер, послуга, хто знайшов, час, координати) заблоковані: рапорт-джерело
     * перевірено або місяць закрито. canEdit — менеджер або супервайзер проєкту.
     */
    public record ItemView(
            @NotNull UUID id,
            @NotNull UUID typeId,
            @NotNull String typeCode,
            @NotNull Map<String, String> typeName,
            @NotNull String number,
            @NotNull String status,
            @NotNull UUID projectId,
            @NotNull String projectCode,
            UUID serviceId,
            String serviceCode,
            @NotNull Map<String, Object> attributes,
            BigDecimal latitude,
            BigDecimal longitude,
            @NotNull OffsetDateTime foundAt,
            UUID foundById,
            String foundByName,
            UUID assetId,
            String assetCode,
            @NotNull @Schema(allowableValues = {"report", "task", "service", "card"}) String source,
            UUID shiftId,
            LocalDate shiftDate,
            UUID reportId,
            UUID taskId,
            Long taskNumber,
            @NotNull boolean locked,
            @NotNull boolean canEdit,
            @NotNull int version,
            @NotNull OffsetDateTime createdAt) {
    }

    public record ItemPage(@NotNull List<ItemView> items, @NotNull long total) {
    }

    /** Подія історії: changes — {"status": ["found", "destroyed"], "attributes.depth": [null, 0.3]}. */
    public record ItemHistoryView(
            @NotNull @Schema(allowableValues = {"create", "update", "status"}) String action,
            @NotNull Map<String, Object> changes,
            UUID reportId,
            UUID shiftId,
            LocalDate shiftDate,
            String assetCode,
            UUID taskId,
            Long taskNumber,
            String authorName,
            @NotNull OffsetDateTime createdAt) {
    }

    /** Рапорт, у якому елемент створено або змінено статус. */
    public record ItemReportLink(
            @NotNull UUID shiftId,
            @NotNull LocalDate date,
            @NotNull String assetCode,
            @NotNull String shiftName,
            @NotNull @Schema(allowableValues = {"create", "status"}) String action,
            String statusTo) {
    }

    public record ItemDetail(
            @NotNull ItemView item,
            @NotNull List<ItemHistoryView> history,
            @NotNull List<ItemReportLink> reports) {
    }

    /** Новий елемент із задачі або з картки послуги. status порожній — перший статус типу; foundAt — зараз. */
    public record ItemCreateRequest(
            @NotNull UUID typeId,
            UUID serviceId,
            String status,
            Map<String, Object> attributes,
            UUID foundById,
            OffsetDateTime foundAt,
            BigDecimal latitude,
            BigDecimal longitude) {
    }

    /**
     * Зміна з картки елемента або із задачі (taskId — у історію). Заблоковані дані створення змінювати не
     * можна ({@code item_locked}); attributes — повний набір полів.
     */
    public record ItemUpdateRequest(
            String status,
            Map<String, Object> attributes,
            UUID foundById,
            BigDecimal latitude,
            BigDecimal longitude,
            UUID taskId,
            @NotNull Integer version) {
    }

    // ---------------------------------------------------------------- у рапорті

    /**
     * Елемент у рапорті. itemId порожній — новий (typeId обов'язковий); інакше — створений у цьому рапорті
     * (змінюється повністю) або наявний (змінюються статус і поля). timeIndex — рядок журналу (індекс у
     * times), serviceId — послуга нового елемента (порожня — із задачі рядка). foundById — людина з бригади.
     */
    public record ReportItemRequest(
            UUID itemId,
            UUID typeId,
            Integer timeIndex,
            UUID serviceId,
            String status,
            Map<String, Object> attributes,
            UUID foundById,
            BigDecimal latitude,
            BigDecimal longitude) {
    }

    /** action: create — створено в цьому рапорті; status — статус змінено (statusFrom → status). */
    public record ReportItemView(
            @NotNull UUID itemId,
            @NotNull String number,
            @NotNull UUID typeId,
            @NotNull Map<String, String> typeName,
            @NotNull @Schema(allowableValues = {"create", "status"}) String action,
            Integer timeIndex,
            UUID serviceId,
            String serviceCode,
            @NotNull String status,
            String statusFrom,
            @NotNull Map<String, Object> attributes,
            UUID foundById,
            String foundByName,
            BigDecimal latitude,
            BigDecimal longitude,
            @NotNull boolean locked) {
    }
}
