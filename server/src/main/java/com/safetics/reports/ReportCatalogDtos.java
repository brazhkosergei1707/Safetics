package com.safetics.reports;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import com.safetics.assets.FieldDefinition;

import io.swagger.v3.oas.annotations.media.Schema;

/** Довідники рапорту: коди операцій і позиції витрат. Поля без @NotNull можуть бути null. */
public final class ReportCatalogDtos {

    private ReportCatalogDtos() {
    }

    /**
     * category: productive — продуктивний час, contractor_npt — непродуктивний з вини підрядника,
     * client_standby — простій з вини замовника, other — інше. billable — оплачуваний.
     * volumeKind — вид обсягу рядка: none — без обсягу, interval — інтервал глибини (буріння: задача
     * свердловини, від / до, усі правила буріння), quantity — кількість в одиниці unit, items — з реєстру
     * елементів (поки лише в довіднику). unit — одиниця введення (m, m2, ha, l, m3, gal, pcs).
     * lineFields — поля рядка (типорозмір, керн…), перевіряються як поля обладнання. Для items: itemTypeId —
     * тип елементів, itemStatus — статус, перехід у який рахується (порожній — рахуються створені), одиниця — шт.
     * drilling = volumeKind interval (сумісність).
     */
    public record ActivityCodeView(
            @NotNull UUID id,
            @NotNull String code,
            @NotNull Map<String, String> name,
            @NotNull @Schema(allowableValues = {"productive", "contractor_npt", "client_standby", "other"}) String category,
            @NotNull boolean billable,
            @NotNull boolean drilling,
            @NotNull @Schema(allowableValues = {"none", "interval", "quantity", "items"}) String volumeKind,
            @Schema(allowableValues = {"m", "m2", "ha", "l", "m3", "gal", "pcs"}) String unit,
            @NotNull List<FieldDefinition> lineFields,
            UUID itemTypeId,
            String itemStatus,
            @NotNull int sortOrder,
            String templateKey,
            @NotNull boolean archived) {
    }

    /**
     * billable порожній — за категорією (продуктивний і простій замовника — так). volumeKind порожній — none
     * (або interval, якщо drilling = true — старий формат); unit для interval — m. lineFields порожні для
     * нового інтервального коду — «Типорозмір» і «Керн»; при зміні порожні — без змін.
     * code після створення не змінюється; вид обсягу й розмірність коду, що вже є в рапортах, — теж.
     */
    public record ActivityCodeRequest(
            @NotBlank String code,
            @NotNull Map<String, String> name,
            @NotBlank @Schema(allowableValues = {"productive", "contractor_npt", "client_standby", "other"}) String category,
            Boolean billable,
            Integer sortOrder,
            Boolean drilling,
            @Schema(allowableValues = {"none", "interval", "quantity", "items"}) String volumeKind,
            @Schema(allowableValues = {"m", "m2", "ha", "l", "m3", "gal", "pcs"}) String unit,
            @Valid List<FieldDefinition> lineFields,
            UUID itemTypeId,
            String itemStatus) {
    }

    /** serialTracked — облік за серійним номером (коронки, розширювачі); fuel — паливо (контроль за нормою). */
    public record ConsumableItemView(
            @NotNull UUID id,
            @NotNull String code,
            @NotNull Map<String, String> name,
            @NotNull String unit,
            @NotNull boolean serialTracked,
            @NotNull boolean fuel,
            String templateKey,
            @NotNull boolean archived,
            @NotNull List<UUID> activityCodeIds) {
    }

    /**
     * activityCodeIds — коди операцій, під рядками яких вноситься позиція (бентоніт → DRL); порожньо —
     * загальна позиція (паливо): розділ «Витрати» рапорту й задачі. null при зміні — без змін.
     * fuel — паливо: факт для контролю витрати за нормою; null при зміні — без змін.
     */
    public record ConsumableItemRequest(
            @NotBlank String code,
            @NotNull Map<String, String> name,
            @NotBlank String unit,
            Boolean serialTracked,
            List<UUID> activityCodeIds,
            Boolean fuel) {

        public ConsumableItemRequest(String code, Map<String, String> name, String unit, Boolean serialTracked) {
            this(code, name, unit, serialTracked, null, null);
        }

        public ConsumableItemRequest(String code, Map<String, String> name, String unit, Boolean serialTracked,
                                     List<UUID> activityCodeIds) {
            this(code, name, unit, serialTracked, activityCodeIds, null);
        }
    }

    /** Коди операцій, які додаються в проєкт. */
    public record ProjectCodesRequest(@NotNull List<UUID> codeIds) {
    }
}
