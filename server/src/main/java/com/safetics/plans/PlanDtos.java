package com.safetics.plans;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.NotNull;

/** План обладнання (календар проєкту): «послуга → основне обладнання, дати з / по», факт з рапортів. */
public final class PlanDtos {

    private PlanDtos() {
    }

    /** Календар проєкту за період [from, to]. canEdit — менеджер (plan.edit) або супервайзер проєкту. */
    public record PlanView(
            @NotNull LocalDate from,
            @NotNull LocalDate to,
            @NotNull List<PlanRig> rigs,
            @NotNull List<PlanItemView> items,
            @NotNull List<PlanFact> facts,
            @NotNull List<UnplannedService> unplanned,
            @NotNull boolean canEdit) {
    }

    /** Основне обладнання проєкту: призначене в періоді або з планом у періоді. */
    public record PlanRig(
            @NotNull UUID assetId,
            @NotNull String assetCode,
            String assetName,
            @NotNull List<PlanPeriod> assignments) {
    }

    /** Призначення обладнання на проєкт (кінець порожній — безстрокове). */
    public record PlanPeriod(@NotNull LocalDate startDate, LocalDate endDate) {
    }

    /** Смуга календаря — задача послуги з обладнанням: id — задача, note — її опис, version — її версія. */
    public record PlanItemView(
            @NotNull UUID id,
            @NotNull long taskNumber,
            @NotNull String taskTitle,
            @NotNull String taskStatusCategory,
            @NotNull UUID assetId,
            @NotNull String assetCode,
            @NotNull UUID serviceId,
            @NotNull String serviceCode,
            String serviceName,
            @NotNull String serviceStatus,
            @NotNull LocalDate startDate,
            @NotNull LocalDate endDate,
            String note,
            @NotNull int version) {
    }

    /** Факт за день: обладнання × дата (дата зміни) × свердловина — хвилини журналу часу й метри інтервалів. */
    public record PlanFact(
            @NotNull UUID assetId,
            @NotNull LocalDate date,
            @NotNull UUID serviceId,
            @NotNull String serviceCode,
            @NotNull int minutes,
            @NotNull BigDecimal meters) {
    }

    /** Послуга проєкту (заплановано / в роботі) без жодного плану. */
    public record UnplannedService(
            @NotNull UUID id,
            @NotNull String code,
            String name,
            @NotNull String status,
            LocalDate plannedStart,
            LocalDate plannedEnd) {
    }

    public record PlanItemRequest(
            @NotNull UUID assetId,
            @NotNull UUID serviceId,
            @NotNull LocalDate startDate,
            @NotNull LocalDate endDate,
            String note,
            Integer version) {
    }

    // ---------------------------------------------------------------- календар персоналу

    /**
     * Календар персоналу за період [from, to]: люди, призначені на проєкт (з посадою й датами призначень),
     * задачі, де виконавець — їхній вхід (з плановими датами в періоді), і факт — участь у бригадах змін.
     * canCreate — менеджер або супервайзер проєкту (нова задача з клітинки).
     */
    public record PeoplePlanView(
            @NotNull LocalDate from,
            @NotNull LocalDate to,
            @NotNull List<PlanPerson> people,
            @NotNull List<PlanPersonTask> tasks,
            @NotNull List<PlanCrewFact> crew,
            @NotNull boolean canCreate) {
    }

    /** Людина на проєкті: посада — з призначення (остання в періоді), userId — вхід (без нього задач немає). */
    public record PlanPerson(
            @NotNull UUID personnelId,
            @NotNull String fullName,
            UUID userId,
            @NotNull UUID positionId,
            @NotNull java.util.Map<String, String> positionName,
            @NotNull List<PlanPeriod> assignments) {
    }

    /** Задача людини: shiftTask — задача зміни (чек-лист, рапорт); overdue — відкрита й план завершення минув. */
    public record PlanPersonTask(
            @NotNull UUID id,
            @NotNull long number,
            @NotNull String title,
            @NotNull String typeCode,
            @NotNull String status,
            @NotNull String statusCategory,
            @NotNull UUID personnelId,
            @NotNull LocalDate startDate,
            @NotNull LocalDate endDate,
            @NotNull boolean shiftTask,
            @NotNull boolean overdue) {
    }

    /** Людина в бригаді зміни: дата, робоча одиниця, зміна, хвилини, відповідальний. */
    public record PlanCrewFact(
            @NotNull UUID personnelId,
            @NotNull LocalDate date,
            @NotNull UUID shiftId,
            @NotNull String assetCode,
            @NotNull String shiftName,
            @NotNull int minutes,
            @NotNull boolean lead) {
    }

    /** Перетин з іншим планом тієї ж бурової — попередження, план зберігається. */
    public record PlanWarning(
            @NotNull String code,
            @NotNull UUID planId,
            @NotNull String serviceCode,
            @NotNull LocalDate startDate,
            @NotNull LocalDate endDate) {
    }

    public record PlanSaveResult(@NotNull PlanItemView item, @NotNull List<PlanWarning> warnings) {
    }
}
