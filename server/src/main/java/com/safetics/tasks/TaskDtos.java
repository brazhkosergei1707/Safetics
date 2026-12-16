package com.safetics.tasks;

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

/** Запити й відповіді API типів задач і задач. Поля без @NotNull можуть бути null. */
public final class TaskDtos {

    private TaskDtos() {
    }

    /**
     * Статус типу задачі. category: new / active / review / done / cancelled — за нею працюють правила.
     * review — «На перевірці»: задача чекає погоджувача (лише для задач, що потребують підтвердження).
     */
    public record TaskStatusDefinition(
            @NotBlank String code,
            @NotNull Map<String, String> label,
            @NotBlank @Schema(allowableValues = {"new", "active", "review", "done", "cancelled"}) String category,
            String color) {
    }

    /**
     * Правило автоматизації. trigger: created — при створенні задачі, status_category — при переході
     * в категорію category. Дія create_service (з 2026-12-12): нова послуга типу serviceType (код) у тому ж
     * проєкті, код — код послуги задачі + codeSuffix (зайнятий — з номером), поля з тим самим ключем
     * копіюються, головна задача — як зазвичай, «пов'язана» з цією задачею. Дія create_subtask: підзадача типу taskType (код), назва — шаблон з {type}, {title},
     * {number}, {service}, {asset}, {shift} (порожньо — «{type}: {service або title}»), виконавець за
     * роллю assignTo (shift_lead — відповідальний зміни задачі, інакше супервайзер), план завершення через
     * dueInDays днів, blockedBy — номер правила (від 0) з тим самим тригером, підзадача якого блокує цю.
     */
    public record TaskRule(
            @NotBlank @Schema(allowableValues = {"created", "status_category"}) String trigger,
            @Schema(allowableValues = {"active", "review", "done", "cancelled"}) String category,
            @Schema(allowableValues = {"create_subtask", "create_service"}) String action,
            String taskType,
            String title,
            @Schema(allowableValues = {"supervisor", "storekeeper", "parent_assignee", "author", "shift_lead", "none"}) String assignTo,
            Integer dueInDays,
            Integer blockedBy,
            String serviceType,
            String codeSuffix) {
    }

    /**
     * subjectKind — предмет задачі (none / service / asset). syncService — задача керує статусом
     * послуги. childrenBlockClose — не закривати, поки є незавершені підзадачі. closingFields —
     * форма закриття. autoCreate — завжди none (задачу «Бурова на проєкті» прибрано 2026-12-12: задачі змін
     * створює зміна за налаштуваннями типу робочої одиниці). requiresApproval —
     * нові задачі типу за замовчуванням потребують підтвердження (тип має статус категорії review).
     */
    public record TaskTypeView(
            @NotNull UUID id,
            @NotNull String code,
            @NotNull Map<String, String> name,
            @NotNull List<TaskStatusDefinition> statuses,
            @NotNull List<FieldDefinition> fields,
            @NotNull List<FieldDefinition> closingFields,
            @NotNull @Schema(allowableValues = {"none", "service", "asset"}) String subjectKind,
            @NotNull boolean syncService,
            @NotNull boolean childrenBlockClose,
            @NotNull List<TaskRule> rules,
            @NotNull @Schema(allowableValues = {"none"}) String autoCreate,
            @NotNull boolean requiresApproval,
            String templateKey,
            @NotNull boolean archived,
            UUID serviceTypeId,
            @NotNull boolean hasCustomer) {
    }

    /** hasCustomer — у задачах типу є поле «Замовник» (порожнє — ні). */
    public record TaskTypeRequest(
            @NotBlank String code,
            @NotNull Map<String, String> name,
            @NotNull @Valid List<TaskStatusDefinition> statuses,
            @Valid List<FieldDefinition> fields,
            @Valid List<FieldDefinition> closingFields,
            @Schema(allowableValues = {"none", "service", "asset"}) String subjectKind,
            Boolean syncService,
            Boolean childrenBlockClose,
            @Valid List<TaskRule> rules,
            @Schema(allowableValues = {"none"}) String autoCreate,
            Boolean requiresApproval,
            UUID serviceTypeId,
            Boolean hasCustomer) {
    }

    /**
     * Задача. statusCategory — категорія поточного статусу. openBlockers — скільки незавершених задач
     * блокують цю; childrenTotal / childrenOpen — підзадачі. requiresApproval — після закриття задача
     * переходить «На перевірку» до погоджувача (approver); performer — хто виконав (до нього повертається).
     */
    public record TaskView(
            @NotNull UUID id,
            @NotNull long number,
            @NotNull UUID projectId,
            @NotNull String projectCode,
            @NotNull UUID typeId,
            @NotNull String typeCode,
            @NotNull String title,
            String description,
            @NotNull String status,
            @NotNull @Schema(allowableValues = {"new", "active", "review", "done", "cancelled"}) String statusCategory,
            UUID assigneeId,
            String assigneeName,
            @NotNull boolean requiresApproval,
            UUID approverId,
            String approverName,
            UUID performerId,
            String performerName,
            UUID authorId,
            String authorName,
            UUID serviceId,
            String serviceCode,
            UUID assetId,
            String assetCode,
            UUID parentId,
            Long parentNumber,
            UUID workShiftId,
            LocalDate plannedStart,
            LocalDate plannedEnd,
            LocalDate forecastEnd,
            OffsetDateTime actualStart,
            OffsetDateTime actualEnd,
            @NotNull Map<String, Object> attributes,
            Map<String, Object> closingValues,
            @NotNull int openBlockers,
            @NotNull int childrenTotal,
            @NotNull int childrenOpen,
            @NotNull int version,
            @NotNull OffsetDateTime createdAt,
            UUID customerId,
            String customerName) {
    }

    /** Коротке посилання на задачу у зв'язках. linkId — для видалення зв'язку. */
    public record TaskRef(
            UUID linkId,
            @NotNull UUID id,
            @NotNull long number,
            @NotNull String title,
            @NotNull String status,
            @NotNull String statusCategory) {
    }

    /** blocks — задачі, які ця блокує; blockedBy — що блокує цю; children — підзадачі. */
    public record TaskLinksView(
            @NotNull List<TaskRef> blocks,
            @NotNull List<TaskRef> blockedBy,
            @NotNull List<TaskRef> related,
            @NotNull List<TaskRef> children) {
    }

    public record TaskHistoryEntry(
            @NotNull long id,
            String userName,
            @NotNull String action,
            Map<String, Object> changes,
            @NotNull OffsetDateTime createdAt) {
    }

    /**
     * Предмет (serviceId / assetId) — за subjectKind типу; задача послуги може мати й обладнання (план у
     * календарі — тоді план. початок обов'язковий). plannedStart обов'язковий для задач без послуги. parentId — батьківська задача того ж проєкту.
     * requiresApproval порожнє — як у типу; approverId порожній — супервайзер проєкту.
     */
    public record TaskCreateRequest(
            @NotNull UUID typeId,
            /** Порожня — «назва типу + номер задачі» («Огляд скважини 181») */
            String title,
            String description,
            UUID assigneeId,
            UUID serviceId,
            UUID assetId,
            UUID parentId,
            LocalDate plannedStart,
            LocalDate plannedEnd,
            Map<String, Object> attributes,
            Boolean requiresApproval,
            UUID approverId,
            UUID customerId,
            String newCustomerName) {
    }

    /** requiresApproval порожнє — без змін. Замовник — як у створенні (тип із «Замовник у задачі»). */
    public record TaskUpdateRequest(
            @NotBlank String title,
            String description,
            UUID assigneeId,
            UUID serviceId,
            UUID assetId,
            LocalDate plannedStart,
            LocalDate plannedEnd,
            LocalDate forecastEnd,
            Map<String, Object> attributes,
            Boolean requiresApproval,
            UUID approverId,
            @NotNull Integer version,
            UUID customerId,
            String newCustomerName) {
    }

    /**
     * closingValues — форма закриття, потрібна при переході в статус категорії done (і «На перевірку»).
     * comment — обов'язковий, коли погоджувач повертає задачу з перевірки.
     */
    public record TaskStatusRequest(
            @NotBlank String status,
            Map<String, Object> closingValues,
            String comment,
            @NotNull Integer version) {
    }

    /** Кого можна обрати погоджувачем: учасники компанії з доступом до проєкту і представники замовника (client). */
    public record ApproverOption(
            @NotNull UUID userId,
            @NotNull String fullName,
            @NotNull boolean client) {
    }

    public record TaskLinkRequest(
            @NotNull UUID taskId,
            @NotBlank @Schema(allowableValues = {"blocks", "blocked_by", "relates"}) String kind) {
    }

    /** Витрата в задачі: лише загальні позиції витрат (без прив'язки до кодів операцій). */
    public record TaskConsumableView(
            @NotNull UUID itemId,
            @NotNull String itemCode,
            @NotNull Map<String, String> itemName,
            @NotNull String unit,
            @NotNull java.math.BigDecimal quantity,
            String comment) {
    }

    public record TaskConsumableRequest(
            @NotNull UUID itemId,
            @NotNull java.math.BigDecimal quantity,
            String comment) {
    }

    /** Витрати задачі замінюються повністю. canEdit — виконавець або менеджер / супервайзер, поки задача відкрита. */
    public record TaskConsumablesView(
            @NotNull List<TaskConsumableView> items,
            @NotNull boolean canEdit) {
    }

    public record TaskConsumablesRequest(@NotNull @Valid List<TaskConsumableRequest> items) {
    }
}
