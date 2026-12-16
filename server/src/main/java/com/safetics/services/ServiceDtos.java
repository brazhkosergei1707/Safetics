package com.safetics.services;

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

import io.swagger.v3.oas.annotations.media.Schema;

/** Запити й відповіді API типів послуг і послуг. Поля без @NotNull можуть бути null. */
public final class ServiceDtos {

    private ServiceDtos() {
    }

    public record ServiceTypeView(
            @NotNull UUID id,
            @NotNull String code,
            @NotNull Map<String, String> name,
            @NotNull List<FieldDefinition> fields,
            @NotNull UUID taskTypeId,
            @Schema(allowableValues = {"m", "m2", "ha", "l", "m3", "gal", "pcs", "order", "h"}) String unit,
            BigDecimal contractQuantity,
            String templateKey,
            @NotNull boolean archived,
            @NotNull String numberPrefix) {
    }

    /**
     * code після створення не змінюється. taskTypeId — тип головної задачі (предмет — послуга); порожній
     * при створенні — створюється новий тип «Виконати …», при зміні — лишається поточний. unit —
     * одиниця обліку обсягів (м, м², га, л, м³, галон, шт, замовлення, год) — одиниця звітів; з неї —
     * розмірність (довжина, площа, об'єм, штуки), у рядку журналу з задачею послуги — лише коди тієї ж
     * розмірності. contractQuantity — обсяг за договором в одиниці типу (за замовчуванням для послуг).
     */
    public record ServiceTypeRequest(
            @NotBlank String code,
            @NotNull Map<String, String> name,
            @NotNull @Valid List<FieldDefinition> fields,
            UUID taskTypeId,
            @Schema(allowableValues = {"m", "m2", "ha", "l", "m3", "gal", "pcs", "order", "h"}) String unit,
            BigDecimal contractQuantity,
            String numberPrefix) {

        public ServiceTypeRequest(String code, Map<String, String> name, List<FieldDefinition> fields, UUID taskTypeId,
                                  String unit) {
            this(code, name, fields, taskTypeId, unit, null, null);
        }
    }

    /**
     * status: planned — заплановано, in_progress — в роботі, completed — завершено, cancelled — скасовано.
     * customerId / customerName — замовник послуги: власний (постійний проєкт) або замовник проєкту.
     * mainTask* і assignee* — головна задача послуги та її виконавець (відповідальний); порожні для
     * того, хто задач не бачить (портал замовника). unit — одиниця типу; contractQuantity — обсяг за
     * договором цієї послуги (порожній — з типу: typeContractQuantity), в одиниці типу. assetId / assetCode —
     * робоча одиниця головної задачі (послуга в календарі одиниці), assetStart / assetEnd — дати цієї смуги.
     */
    public record ServiceView(
            @NotNull UUID id,
            @NotNull UUID projectId,
            @NotNull String projectCode,
            @NotNull UUID typeId,
            @NotNull String typeCode,
            @NotNull String code,
            String name,
            UUID customerId,
            String customerName,
            @NotNull @Schema(allowableValues = {"planned", "in_progress", "completed", "cancelled"}) String status,
            @NotNull Map<String, Object> attributes,
            LocalDate plannedStart,
            LocalDate plannedEnd,
            OffsetDateTime actualStart,
            OffsetDateTime actualEnd,
            String cancelReason,
            UUID mainTaskId,
            Long mainTaskNumber,
            UUID mainTaskTypeId,
            UUID assigneeId,
            String assigneeName,
            @NotNull boolean datesFromPlan,
            String unit,
            BigDecimal contractQuantity,
            BigDecimal typeContractQuantity,
            UUID assetId,
            String assetCode,
            LocalDate assetStart,
            LocalDate assetEnd,
            @NotNull int version,
            @NotNull OffsetDateTime createdAt) {
    }

    /**
     * customerId — лише для проєкту без замовника, де він обов'язковий; newCustomerName замість нього —
     * новий замовник з цією назвою (потрібен client.create). assigneeId — відповідальний (виконавець головної
     * задачі); порожній — супервайзер проєкту. Замовник відповідального не обирає. assetId — робоча одиниця
     * проєкту, тип якої виконує тип послуги: головна задача отримує її й дати (plannedStart обов'язковий) —
     * послуга з'являється в календарі одиниці; замовник одиницю не обирає.
     */
    /** code порожній — номер присвоюється: префікс типу + порядковий номер у проєкті й типі (BH-001); name порожня — номер. */
    public record ServiceCreateRequest(
            @NotNull UUID typeId,
            String code,
            String name,
            UUID customerId,
            String newCustomerName,
            @NotNull Map<String, Object> attributes,
            LocalDate plannedStart,
            LocalDate plannedEnd,
            UUID assigneeId,
            BigDecimal contractQuantity,
            UUID assetId) {
    }

    /**
     * assigneeId змінює виконавця головної задачі (поки вона відкрита); замовник його не змінює. assetId —
     * робоча одиниця головної задачі: з одиницею plannedStart / plannedEnd — дати її смуги в календарі;
     * порожній — послуга знімається з календаря одиниці (смуги інших задач лишаються).
     */
    public record ServiceUpdateRequest(
            @NotBlank String code,
            String name,
            UUID customerId,
            String newCustomerName,
            @NotNull Map<String, Object> attributes,
            LocalDate plannedStart,
            LocalDate plannedEnd,
            UUID assigneeId,
            BigDecimal contractQuantity,
            UUID assetId,
            @NotNull Integer version) {
    }

    /**
     * Прогрес послуги з рядків журналу (усі збережені рапорти) і окремої секції «Обсяги»: done — виконано в
     * одиниці unit (одиниця типу або, якщо вона без розмірності, — базова одиниця коду); contract — обсяг за
     * договором; remaining і percent — порожні без договору. minutes — час рядків з обсягом, productivity —
     * обсяг за годину. Для інтервалу — reachedDepth (найбільше «до») і drilledMeters.
     */
    public record ServiceProgress(
            @NotNull UUID serviceId,
            String unit,
            @NotNull BigDecimal done,
            BigDecimal contract,
            BigDecimal remaining,
            BigDecimal percent,
            @NotNull boolean overContract,
            @NotNull long minutes,
            BigDecimal productivity,
            BigDecimal reachedDepth,
            BigDecimal drilledMeters) {
    }

    /** Замовник для вибору в послузі проєкту без замовника. */
    public record CustomerOption(@NotNull UUID id, @NotNull String name) {
    }

    /** Значення форми закриття головної задачі (фактична глибина тощо). */
    public record CompleteServiceRequest(Map<String, Object> closingValues) {
    }

    public record CancelServiceRequest(@NotBlank String reason) {
    }
}
