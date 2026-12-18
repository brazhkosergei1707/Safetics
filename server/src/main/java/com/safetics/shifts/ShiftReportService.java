package com.safetics.shifts;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.safetics.alerts.AlertService;
import com.safetics.assets.AttributeValidator;
import com.safetics.assets.FieldDefinition;
import com.safetics.core.audit.AuditService;
import com.safetics.monthly.MonthCloses;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;
import com.safetics.items.ItemService;
import com.safetics.projects.ProjectDtos.ProjectView;
import com.safetics.projects.ProjectRoles;
import com.safetics.projects.ProjectService;
import com.safetics.reports.Units;
import com.safetics.reports.VolumeService;
import com.safetics.services.ServiceDtos.ServiceProgress;
import com.safetics.shifts.ShiftDtos.WorkShiftView;
import com.safetics.shifts.ShiftReportDtos.CodeTotal;
import com.safetics.shifts.ShiftReportDtos.ConsumableRequest;
import com.safetics.warehouse.StockService;
import com.safetics.shifts.ShiftReportDtos.ConsumableView;
import com.safetics.shifts.ShiftReportDtos.CorrectionView;
import com.safetics.shifts.ShiftReportDtos.DrillIntervalRequest;
import com.safetics.shifts.ShiftReportDtos.IntervalRequest;
import com.safetics.shifts.ShiftReportDtos.IntervalStart;
import com.safetics.shifts.ShiftReportDtos.IntervalView;
import com.safetics.shifts.ShiftReportDtos.MeterRequest;
import com.safetics.shifts.ShiftReportDtos.MeterView;
import com.safetics.shifts.ShiftReportDtos.QuantityRequest;
import com.safetics.shifts.ShiftReportDtos.QuantityView;
import com.safetics.shifts.ShiftReportDtos.ReportCorrectionRequest;
import com.safetics.shifts.ShiftReportDtos.ReportEventView;
import com.safetics.shifts.ShiftReportDtos.ReportTaskOption;
import com.safetics.shifts.ShiftReportDtos.ReportIssue;
import com.safetics.shifts.ShiftReportDtos.ReportTotals;
import com.safetics.shifts.ShiftReportDtos.ShiftReportRequest;
import com.safetics.shifts.ShiftReportDtos.ShiftReportView;
import com.safetics.shifts.ShiftReportDtos.TimeEntryRequest;
import com.safetics.shifts.ShiftReportDtos.TimeEntryView;
import com.safetics.shifts.ShiftReportDtos.VolumeRequest;
import com.safetics.shifts.ShiftReportDtos.VolumeTotal;
import com.safetics.shifts.ShiftReportDtos.VolumeView;
import com.safetics.tasks.TaskDtos.TaskView;
import com.safetics.tasks.TaskWorkflow;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Змінний рапорт: чернетка → подано → перевірено / повернуто / виправлено замовником (крок 6а).
 *
 * <p>Заповнюють бурильник зміни (виконавець задачі «Змінний рапорт»), супервайзер проєкту й
 * менеджер. Збереження переводить задачу рапорту в «Чернетка» (якщо її не блокує чек-лист),
 * подання — у «Подано»; подати можна лише без помилок журналу часу і без незавершених блокуючих
 * задач (чек-лист). Після подання рапорт і бригаду змінити не можна; повернути в чернетку —
 * менеджер або супервайзер.
 */
@Service
public class ShiftReportService {

    static final String REPORT_TASK_TYPE = "shift_report";
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final TypeReference<Map<String, String>> NAME = new TypeReference<>() {
    };
    private static final TypeReference<Map<String, Object>> VALUES = new TypeReference<>() {
    };
    private static final TypeReference<List<FieldDefinition>> FIELDS = new TypeReference<>() {
    };
    /** Поля інтервалу, що мають окремі властивості в запиті й IntervalView. */
    private static final Set<String> INTERVAL_KEYS = Set.of("coreSize", "coreLength");

    /** Код операції для рядка: вид обсягу, одиниця, поля рядка. */
    private record CodeMeta(String code, String name, String category, boolean billable, String kind, String unit,
                            List<FieldDefinition> fields, boolean archived) {
        boolean interval() {
            return "interval".equals(kind);
        }

        boolean quantity() {
            return "quantity".equals(kind);
        }
    }

    /** Задача рядка: послуга й одиниця її типу. */
    private record TaskService(UUID serviceId, String unit) {
    }

    /** Рядок обсягу: інтервал (для інтервального коду й старих інтервалів) і обсяг. */
    private record VolumeRow(UUID timeId, IntervalView interval, VolumeView volume) {
    }

    /** Статуси, у яких рапорт редагує підрядник (повернутий і виправлений замовником — теж). */
    static final Set<String> EDITABLE = Set.of("draft", "returned", "corrected");

    private record ReportRow(UUID id, String status, String notes, int version, OffsetDateTime submittedAt,
                             String submittedByName, OffsetDateTime acceptedAt, UUID correctionId) {
    }

    /**
     * Запропоновані замовником значення (payload події corrected). intervals — старий формат (до V25),
     * нові правки несуть інтервали в рядках часу.
     */
    public record CorrectionPayload(List<TimeEntryRequest> times, List<IntervalRequest> intervals,
                             List<QuantityRequest> quantities) {

        List<IntervalRequest> legacyIntervals() {
            return intervals == null ? List.of() : intervals;
        }
    }

    private final JdbcClient db;
    private final JsonMapper json;
    private final ProjectService projects;
    private final ProjectRoles roles;
    private final WorkShiftService shifts;
    private final TaskWorkflow tasks;
    private final AuditService audit;
    private final AlertService alerts;
    private final MonthCloses months;
    private final VolumeService volumes;
    private final ItemService items;

    private final StockService stock;
    private final com.safetics.warehouse.FuelService fuel;
    private final com.safetics.warehouse.SerialService serials;

    public ShiftReportService(JdbcClient db, JsonMapper json, ProjectService projects, ProjectRoles roles,
                              WorkShiftService shifts, TaskWorkflow tasks, AuditService audit, AlertService alerts,
                              MonthCloses months, VolumeService volumes, ItemService items, StockService stock,
                              com.safetics.warehouse.FuelService fuel, com.safetics.warehouse.SerialService serials) {
        this.stock = stock;
        this.fuel = fuel;
        this.serials = serials;
        this.volumes = volumes;
        this.items = items;
        this.db = db;
        this.json = json;
        this.projects = projects;
        this.roles = roles;
        this.shifts = shifts;
        this.tasks = tasks;
        this.audit = audit;
        this.alerts = alerts;
        this.months = months;
    }

    // ---------------------------------------------------------------- читання

    @Transactional(readOnly = true)
    public ShiftReportView get(UUID shiftId) {
        WorkShiftView shift = shifts.get(shiftId);
        ProjectView project = projects.get(shift.projectId());
        Optional<ReportRow> report = row(shiftId);
        UUID reportId = report.map(ReportRow::id).orElse(null);

        List<IntervalView> intervals = reportId == null ? List.of() : intervals(reportId);
        List<TimeEntryView> times = reportId == null ? List.of() : times(reportId);
        List<QuantityView> quantities = reportId == null ? List.of() : quantities(reportId);
        List<ConsumableView> consumables = reportId == null ? List.of() : consumables(reportId);
        List<MeterView> meters = meters(shift, reportId);
        Map<UUID, BigDecimal> lastDepth = lastDepths(shift);

        List<ReportIssue> errors = timeErrors(times, shift.durationMinutes());
        List<ReportIssue> warnings = warnings(intervals, times, meters, lastDepth);
        if (reportId != null) {
            warnings.addAll(overContract(times));
        }
        UUID reportTask = reportTaskId(shiftId).orElse(null);
        String status = report.map(ReportRow::status).orElse("new");
        // Закритий місяць (звіт затверджено) — рапорт лише для читання
        boolean open = "active".equals(project.status()) && !months.isClosed(shift.projectId(), shift.date());
        boolean onSite = manage() || roles.isSupervisor(project);
        Optional<TaskView> task = reportTask == null ? Optional.empty() : tasks.find(reportTask);
        boolean assignee = task.map(t -> t.assigneeId() != null && t.assigneeId().equals(currentUserId())).orElse(false);
        boolean approver = task.map(t -> t.requiresApproval() && currentUserId() != null
                && currentUserId().equals(t.approverId())).orElse(false)
                && tasks.approverIsContractor(reportTask).orElse(false);
        boolean editable = "new".equals(status) || EDITABLE.contains(status);
        UUID correctionId = report.map(ReportRow::correctionId).orElse(null);
        return new ShiftReportView(shiftId, reportId, status, shift.date(), shift.startsAt(), shift.durationMinutes(),
                report.map(ReportRow::notes).orElse(null), times, intervals, quantities, consumables, meters,
                totals(times, intervals, quantities), errors, warnings, reportId == null ? prefill(shift, lastDepth) : List.of(),
                open && editable && (onSite || assignee),
                open && (("submitted".equals(status) && onSite) || ("accepted".equals(status) && manage())),
                reportTask, report.map(ReportRow::submittedAt).orElse(null),
                report.map(ReportRow::submittedByName).orElse(null), report.map(ReportRow::version).orElse(0),
                report.map(ReportRow::acceptedAt).orElse(null), reportId == null ? List.of() : events(reportId),
                "corrected".equals(status) && correctionId != null ? correction(correctionId) : null,
                open && "corrected".equals(status) && (onSite || assignee), taskOptions(shift.projectId(), times),
                open && "submitted".equals(status) && approver,
                task.filter(TaskView::requiresApproval).map(TaskView::approverName).orElse(null),
                allowedCodes(shift),
                // Портал (без item.view) — лише типи «видно замовнику»
                reportId == null ? List.of() : items.reportItems(reportId, !hasAuthority("item.view")));
    }

    /** «Заміна інструменту»: рядки рапорту, номери на буровій і на складах проєкту. */
    @Transactional(readOnly = true)
    public com.safetics.warehouse.WarehouseDtos.ReportSerialsView serials(UUID shiftId) {
        WorkShiftView shift = shifts.get(shiftId);
        UUID reportId = row(shiftId).map(ReportRow::id).orElse(null);
        return serials.reportSerials(reportId, shift.projectId(), shift.assetId());
    }

    // ---------------------------------------------------------------- зміни

    @Transactional
    public ShiftReportView save(UUID shiftId, ShiftReportRequest request) {
        WorkShiftView shift = shifts.get(shiftId);
        ProjectView project = openProject(shift.projectId());
        months.requireOpen(shift.projectId(), shift.date());
        requireEditor(project, shiftId);
        Optional<ReportRow> existing = row(shiftId);
        if (existing.map(r -> !EDITABLE.contains(r.status())).orElse(false)) {
            throw ApiException.conflict("report_submitted");
        }
        int version = existing.map(ReportRow::version).orElse(0);
        if (request.version() != version) {
            throw ApiException.conflict("stale_version");
        }
        validate(shift, request);

        UUID companyId = TenantContext.requireCompanyId();
        UUID reportId;
        if (existing.isEmpty()) {
            reportId = db.sql("""
                            insert into shift_report (company_id, shift_id, notes, created_by)
                            values (?, ?, ?, ?)
                            returning id
                            """)
                    .params(companyId, shiftId, blankToNull(request.notes()), currentUserId())
                    .query(UUID.class).single();
        } else {
            reportId = existing.get().id();
            int updated = db.sql("""
                            update shift_report set notes = ?, version = version + 1, updated_at = now()
                            where id = ? and version = ? and status in ('draft', 'returned', 'corrected')
                            """)
                    .params(blankToNull(request.notes()), reportId, version).update();
            if (updated == 0) {
                throw ApiException.conflict("stale_version");
            }
            for (String table : List.of("shift_report_time", "shift_report_volume", "shift_report_quantity",
                    "shift_report_consumable", "shift_report_meter")) {
                db.sql("delete from " + table + " where report_id = ?").param(reportId).update();
            }
        }
        insertRows(companyId, reportId, request);
        if (request.serials() != null) {
            serials.saveReport(reportId, request.serials(), shift.projectId(), shift.assetId());
        }
        if (request.items() != null) {
            items.applyReport(new ItemService.ReportContext(shift.projectId(), shiftId, shift.startsAt(), shift.assetId(),
                    reportId), request.items(), itemRows(request.times()));
        }
        insertItemVolumes(companyId, reportId, request.times());
        syncTaskLinks(shiftId, reportId);
        audit.record("shift_report", reportId, existing.isEmpty() ? "create" : "update",
                Map.of("shiftId", shiftId, "times", request.times().size()));
        // Чернетка: задача рапорту «в роботі», якщо чек-лист уже не блокує (повернутий — лишається «Повернуто»)
        if (existing.map(r -> "draft".equals(r.status())).orElse(true)) {
            reportTaskId(shiftId).ifPresent(task -> tasks.moveToStatus(task, "draft", "active", false));
        }
        return get(shiftId);
    }

    @Transactional
    public ShiftReportView submit(UUID shiftId, int version) {
        WorkShiftView shift = shifts.get(shiftId);
        ProjectView project = openProject(shift.projectId());
        months.requireOpen(shift.projectId(), shift.date());
        requireEditor(project, shiftId);
        ReportRow report = row(shiftId).orElseThrow(() -> ApiException.conflict("report_not_saved"));
        if (!EDITABLE.contains(report.status())) {
            throw ApiException.conflict("report_submitted");
        }
        if (report.version() != version) {
            throw ApiException.conflict("stale_version");
        }
        if (!timeErrors(times(report.id()), shift.durationMinutes()).isEmpty()) {
            throw ApiException.conflict("report_incomplete");
        }
        Optional<UUID> reportTask = reportTaskId(shiftId);
        if (reportTask.flatMap(tasks::find).map(TaskView::openBlockers).orElse(0) > 0) {
            throw ApiException.conflict("checklist_required");
        }
        db.sql("""
                        update shift_report set status = 'submitted', submitted_at = now(), submitted_by = ?,
                                                correction_id = null, version = version + 1, updated_at = now()
                        where id = ?
                        """)
                .params(currentUserId(), report.id()).update();
        stock.syncReport(report.id());
        fuel.checkReport(report.id());
        event(report.id(), "submitted", null, snapshot(report.id()));
        // Задача рапорту — «Подано» (на перевірці) і на погоджувача
        reportTask.ifPresent(task -> tasks.moveToStatus(task, "submitted", "review", true));
        updateEngineHours(report.id());
        audit.record("shift_report", report.id(), "submit", Map.of("shiftId", shiftId));
        return get(shiftId);
    }

    /** Подано → чернетка: менеджер або супервайзер проєкту; перевірено → чернетка — лише менеджер (переробка місяця). */
    @Transactional
    public ShiftReportView reopen(UUID shiftId, int version) {
        WorkShiftView shift = shifts.get(shiftId);
        ProjectView project = openProject(shift.projectId());
        months.requireOpen(shift.projectId(), shift.date());
        if (!manage() && !roles.isSupervisor(project)) {
            throw forbidden();
        }
        ReportRow report = row(shiftId).orElseThrow(ApiException::notFound);
        boolean accepted = "accepted".equals(report.status());
        if (!"submitted".equals(report.status()) && !accepted) {
            throw ApiException.conflict("report_not_submitted");
        }
        if (accepted && !manage()) {
            throw forbidden();
        }
        if (report.version() != version) {
            throw ApiException.conflict("stale_version");
        }
        db.sql("""
                        update shift_report set status = 'draft', submitted_at = null, submitted_by = null,
                                                accepted_at = null, accepted_by = null, correction_id = null,
                                                version = version + 1, updated_at = now()
                        where id = ?
                        """)
                .param(report.id()).update();
        stock.syncReport(report.id());
        event(report.id(), "reopened", null, null);
        reportTaskId(shiftId).ifPresent(task -> tasks.moveToStatus(task, "draft", "active", false, true));
        audit.record("shift_report", report.id(), "reopen", Map.of("shiftId", shiftId));
        return get(shiftId);
    }

    /** Подано або перевірено — бригаду зміни вже не змінити. */
    public boolean isSubmitted(UUID shiftId) {
        return row(shiftId).map(r -> "submitted".equals(r.status()) || "accepted".equals(r.status())).orElse(false);
    }

    // ---------------------------------------------------------------- перевірка замовником (6а)

    /**
     * Погоджувач рапорту — працівник підрядника (супервайзер): тоді перевіряє він, а не замовник. Порожньо,
     * якщо підтвердження не потрібне або погоджувач — представник замовника.
     */
    public boolean contractorApproves(UUID shiftId) {
        return reportTaskId(shiftId).flatMap(tasks::approverIsContractor).orElse(false);
    }

    /** Погоджувач-підрядник (супервайзер) приймає поданий рапорт: «Перевірено» остаточно. */
    @Transactional
    public ShiftReportView approve(UUID shiftId, int version) {
        requireContractorApprover(shiftId);
        accept(shiftId, version);
        return get(shiftId);
    }

    /** Погоджувач-підрядник повертає рапорт з коментарем. */
    @Transactional
    public ShiftReportView returnByApprover(UUID shiftId, int version, String comment) {
        requireContractorApprover(shiftId);
        returnReport(shiftId, version, comment);
        return get(shiftId);
    }

    private void requireContractorApprover(UUID shiftId) {
        UUID taskId = reportTaskId(shiftId).orElseThrow(() -> forbidden());
        boolean approver = tasks.find(taskId)
                .map(t -> t.requiresApproval() && currentUserId() != null && currentUserId().equals(t.approverId()))
                .orElse(false);
        if (!approver || !tasks.approverIsContractor(taskId).orElse(false)) {
            throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "approver_only", Map.of());
        }
    }

    /** Замовник прийняв подане: «Перевірено», задача рапорту закривається. Права — у ReportReviewService. */
    @Transactional
    public void accept(UUID shiftId, int version) {
        ReportRow report = forReview(shiftId, version);
        db.sql("""
                        update shift_report set status = 'accepted', accepted_at = now(), accepted_by = ?,
                                                version = version + 1, updated_at = now()
                        where id = ?
                        """)
                .params(currentUserId(), report.id()).update();
        stock.syncReport(report.id());
        event(report.id(), "accepted", null, null);
        reportTaskId(shiftId).ifPresent(task -> tasks.moveToStatus(task, "reviewed", "done", false));
        audit.record("shift_report", report.id(), "accept", Map.of("shiftId", shiftId));
    }

    /** Замовник повернув з коментарем: підрядник править і подає знову. */
    @Transactional
    public void returnReport(UUID shiftId, int version, String comment) {
        ReportRow report = forReview(shiftId, version);
        db.sql("update shift_report set status = 'returned', version = version + 1, updated_at = now() where id = ?")
                .param(report.id()).update();
        stock.syncReport(report.id());
        event(report.id(), "returned", comment.trim(), null);
        afterClientChange(shiftId, "report_returned", comment);
        audit.record("shift_report", report.id(), "return", Map.of("shiftId", shiftId));
    }

    /**
     * Замовник виправив журнал часу, інтервали чи обсяги: значення зберігаються окремо (рапорт не
     * змінюється), підрядник погоджується або править і подає знову.
     */
    @Transactional
    public void correct(UUID shiftId, ReportCorrectionRequest request) {
        ReportRow report = forReview(shiftId, request.version());
        WorkShiftView shift = shifts.get(shiftId);
        // Перевірка тими ж правилами; витрати й лічильники — з рапорту як є
        validate(shift, new ShiftReportRequest(null, request.times(), request.quantities(),
                consumableRequests(report.id()), meterRequests(report.id()), report.version()), false);
        if (!timeErrors(previewTimes(request.times()), shift.durationMinutes()).isEmpty()) {
            throw ApiException.validation("times", "incomplete");
        }
        UUID eventId = event(report.id(), "corrected", request.comment().trim(),
                json.writeValueAsString(new CorrectionPayload(request.times(), List.of(), request.quantities())));
        db.sql("""
                        update shift_report set status = 'corrected', correction_id = ?, version = version + 1, updated_at = now()
                        where id = ?
                        """)
                .params(eventId, report.id()).update();
        stock.syncReport(report.id());
        afterClientChange(shiftId, "report_corrected", request.comment());
        audit.record("shift_report", report.id(), "correct", Map.of("shiftId", shiftId));
    }

    /** Підрядник погоджується з правкою замовника: значення замовника переносяться в рапорт, «Перевірено». */
    @Transactional
    public ShiftReportView agree(UUID shiftId, int version) {
        WorkShiftView shift = shifts.get(shiftId);
        ProjectView project = openProject(shift.projectId());
        months.requireOpen(shift.projectId(), shift.date());
        requireEditor(project, shiftId);
        ReportRow report = row(shiftId).orElseThrow(ApiException::notFound);
        if (!"corrected".equals(report.status()) || report.correctionId() == null) {
            throw ApiException.conflict("report_not_corrected");
        }
        if (report.version() != version) {
            throw ApiException.conflict("stale_version");
        }
        CorrectionPayload payload = json.readValue(db.sql("select payload from shift_report_event where id = ?")
                .param(report.correctionId()).query(String.class).single(), CorrectionPayload.class);
        UUID clientId = db.sql("select author_id from shift_report_event where id = ?").param(report.correctionId())
                .query(UUID.class).optional().orElse(null);
        UUID companyId = TenantContext.requireCompanyId();
        for (String table : List.of("shift_report_time", "shift_report_volume", "shift_report_quantity")) {
            db.sql("delete from " + table + " where report_id = ?").param(report.id()).update();
        }
        insertRows(companyId, report.id(), new ShiftReportRequest(null, payload.times(), payload.quantities(),
                List.of(), List.of(), version));
        insertItemVolumes(companyId, report.id(), payload.times());
        insertLegacyIntervals(companyId, report.id(), payload.legacyIntervals());
        syncTaskLinks(shiftId, report.id());
        db.sql("""
                        update shift_report set status = 'accepted', accepted_at = now(), accepted_by = ?,
                                                version = version + 1, updated_at = now()
                        where id = ?
                        """)
                .params(clientId, report.id()).update();
        stock.syncReport(report.id());
        event(report.id(), "agreed", null, null);
        reportTaskId(shiftId).ifPresent(task -> tasks.moveToStatus(task, "reviewed", "done", false));
        audit.record("shift_report", report.id(), "agree", Map.of("shiftId", shiftId));
        return get(shiftId);
    }

    private ReportRow forReview(UUID shiftId, int version) {
        WorkShiftView shift = shifts.get(shiftId);
        openProject(shift.projectId());
        months.requireOpen(shift.projectId(), shift.date());
        ReportRow report = row(shiftId).orElseThrow(ApiException::notFound);
        if (!"submitted".equals(report.status())) {
            throw ApiException.conflict("report_not_submitted");
        }
        if (report.version() != version) {
            throw ApiException.conflict("stale_version");
        }
        return report;
    }

    /** Повернуто / виправлено замовником: задача рапорту — «Повернуто», алерт її виконавцю й супервайзерам проєкту. */
    private void afterClientChange(UUID shiftId, String kind, String comment) {
        WorkShiftView shift = shifts.get(shiftId);
        Optional<UUID> task = reportTaskId(shiftId);
        task.ifPresent(id -> tasks.moveToStatus(id, "returned", "active", false));
        Set<UUID> users = new HashSet<>(db.sql("""
                        select r.user_id
                        from project_responsible r
                                 join membership m on m.company_id = r.company_id and m.user_id = r.user_id and m.status = 'active'
                        where r.project_id = ? and r.role = 'supervisor' and user_can_login(r.user_id)
                        """)
                .param(shift.projectId()).query(UUID.class).list());
        task.flatMap(tasks::find).map(TaskView::assigneeId).ifPresent(users::add);
        String text = shift.assetCode() + " · " + shift.date() + " · " + shift.shiftName() + ": " + comment.trim();
        alerts.notifyUsers(shift.projectId(), kind, text, task.orElse(null), users);
    }

    private UUID event(UUID reportId, String kind, String comment, String payload) {
        return db.sql("""
                        insert into shift_report_event (company_id, report_id, kind, comment, payload, author_id)
                        values (?, ?, ?, ?, cast(? as jsonb), ?)
                        returning id
                        """)
                .params(TenantContext.requireCompanyId(), reportId, kind, comment, payload, currentUserId())
                .query(UUID.class).single();
    }

    /** Знімок рапорту на момент подання (версія). */
    private String snapshot(UUID reportId) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("times", times(reportId));
        content.put("intervals", intervals(reportId));
        content.put("quantities", quantities(reportId));
        content.put("consumables", consumables(reportId));
        content.put("meters", meterRequests(reportId));
        return json.writeValueAsString(content);
    }

    private List<ReportEventView> events(UUID reportId) {
        return db.sql("""
                        select e.kind, e.comment, u.full_name, e.created_at
                        from shift_report_event e left join app_user u on u.id = e.author_id
                        where e.report_id = ?
                        order by e.created_at, e.id
                        """)
                .param(reportId)
                .query((rs, n) -> new ReportEventView(rs.getString("kind"), rs.getString("comment"), rs.getString("full_name"),
                        rs.getObject("created_at", OffsetDateTime.class)))
                .list();
    }

    private CorrectionView correction(UUID eventId) {
        return db.sql("""
                        select e.comment, e.payload, u.full_name, e.created_at
                        from shift_report_event e left join app_user u on u.id = e.author_id
                        where e.id = ?
                        """)
                .param(eventId)
                .query((rs, n) -> {
                    CorrectionPayload payload = json.readValue(rs.getString("payload"), CorrectionPayload.class);
                    List<TimeEntryView> times = previewTimes(payload.times());
                    List<IntervalView> intervals = new ArrayList<>();
                    times.forEach(t -> {
                        if (t.interval() != null) {
                            intervals.add(t.interval());
                        }
                    });
                    intervals.addAll(previewIntervals(payload.legacyIntervals()));
                    return new CorrectionView(rs.getString("comment"), rs.getString("full_name"),
                            rs.getObject("created_at", OffsetDateTime.class), times, intervals,
                            previewQuantities(payload.quantities()),
                            totals(times, intervals, previewQuantities(payload.quantities())));
                })
                .single();
    }

    /** Рядки з запиту (правки замовника) у вигляді рапорту — з назвами кодів, задач і свердловин. */
    private List<TimeEntryView> previewTimes(List<TimeEntryRequest> requests) {
        List<TimeEntryView> result = new ArrayList<>();
        for (TimeEntryRequest time : requests) {
            CodeMeta code = codeMeta(time.activityCodeId())
                    .orElse(new CodeMeta("?", "{}", "other", false, "none", null, List.of(), false));
            Object[] task = time.taskId() == null ? null : asSystem(() -> db.sql("""
                            select t.number, t.title, t.service_id, s.code, st.unit
                            from task t
                                     left join service s on s.id = t.service_id
                                     left join service_type st on st.id = s.service_type_id
                            where t.id = ?
                            """)
                    .param(time.taskId()).query((rs, n) -> new Object[] {rs.getLong("number"), rs.getString("title"),
                            rs.getObject("service_id", UUID.class), rs.getString("code"), rs.getString("unit")})
                    .optional().orElse(null));
            IntervalView interval = null;
            VolumeView volume = null;
            DrillIntervalRequest drill = time.interval();
            if (task != null && task[2] != null) {
                Map<String, Object> fields = lineValues(code, time);
                if (drill != null) {
                    BigDecimal meters = drill.depthTo().subtract(drill.depthFrom());
                    interval = new IntervalView(true, (UUID) task[2], (String) task[3], drill.depthFrom(), drill.depthTo(),
                            meters, drill.coreSize(), drill.coreLength(), recovery(drill.coreLength(), meters), drill.comment());
                    volume = volumeView((UUID) task[2], (String) task[3], (String) task[4], "m", meters, fields, drill.comment());
                } else if (time.volume() != null && code.unit() != null) {
                    volume = volumeView((UUID) task[2], (String) task[3], (String) task[4], code.unit(),
                            Units.toBase(code.unit(), time.volume().quantity()), fields, time.volume().comment());
                }
            }
            result.add(new TimeEntryView(time.startMinute(), time.endMinute(), time.activityCodeId(), code.code(),
                    json.readValue(code.name(), NAME), code.category(), code.billable(), code.interval(), code.kind(),
                    code.unit(), time.taskId(), task == null ? null : (Long) task[0], task == null ? null : (String) task[1],
                    time.comment(), interval, volume));
        }
        result.sort(Comparator.comparingInt(TimeEntryView::startMinute));
        return result;
    }

    private Optional<CodeMeta> codeMeta(UUID codeId) {
        return db.sql("""
                        select code, name, category, billable, volume_kind, unit, line_fields, archived_at is not null as archived
                        from activity_code where id = ?
                        """)
                .param(codeId)
                .query((rs, n) -> new CodeMeta(rs.getString("code"), rs.getString("name"), rs.getString("category"),
                        rs.getBoolean("billable"), rs.getString("volume_kind"), rs.getString("unit"),
                        json.readValue(rs.getString("line_fields"), FIELDS), rs.getBoolean("archived")))
                .optional();
    }

    /** Поля рядка з запиту: fields + типорозмір і керн інтервалу (окремі властивості — сумісність). */
    private static Map<String, Object> lineInput(TimeEntryRequest time) {
        Map<String, Object> input = new LinkedHashMap<>();
        if (time.interval() != null) {
            if (time.interval().fields() != null) {
                input.putAll(time.interval().fields());
            }
            if (time.interval().coreSize() != null) {
                input.put("coreSize", time.interval().coreSize());
            }
            if (time.interval().coreLength() != null) {
                input.put("coreLength", time.interval().coreLength());
            }
        } else if (time.volume() != null && time.volume().fields() != null) {
            input.putAll(time.volume().fields());
        }
        return input;
    }

    /** Нормалізовані значення полів рядка за схемою коду (помилки — у validate). */
    private static Map<String, Object> lineValues(CodeMeta code, TimeEntryRequest time) {
        return new LinkedHashMap<>(AttributeValidator.validate(code.fields(), lineInput(time)).values());
    }

    /** Обсяг рядка у view: base — у базовій одиниці; в одиниці коду і в одиниці звітів послуги. */
    private static VolumeView volumeView(UUID serviceId, String serviceCode, String serviceTypeUnit, String codeUnit,
                                         BigDecimal base, Map<String, Object> fields, String comment) {
        String reportUnit = Units.reportUnit(serviceTypeUnit, codeUnit);
        return new VolumeView(serviceId, serviceCode, Units.plain(Units.fromBase(codeUnit, base)), codeUnit,
                Units.plain(Units.fromBase(reportUnit, base)), reportUnit, fields, comment);
    }

    private List<IntervalView> previewIntervals(List<IntervalRequest> requests) {
        List<IntervalView> result = new ArrayList<>();
        for (IntervalRequest interval : requests) {
            String code = db.sql("select code from service where id = ?").param(interval.serviceId()).query(String.class)
                    .optional().orElse("?");
            BigDecimal meters = interval.depthTo().subtract(interval.depthFrom());
            result.add(new IntervalView(false, interval.serviceId(), code, interval.depthFrom(), interval.depthTo(), meters,
                    interval.coreSize(), interval.coreLength(), recovery(interval.coreLength(), meters), interval.comment()));
        }
        return result;
    }

    private List<QuantityView> previewQuantities(List<QuantityRequest> requests) {
        List<QuantityView> result = new ArrayList<>();
        for (QuantityRequest quantity : requests) {
            Object[] service = db.sql("""
                            select s.code, st.unit from service s join service_type st on st.id = s.service_type_id where s.id = ?
                            """)
                    .param(quantity.serviceId()).query((rs, n) -> new Object[] {rs.getString("code"), rs.getString("unit")})
                    .optional().orElse(new Object[] {"?", null});
            result.add(new QuantityView(quantity.serviceId(), (String) service[0], (String) service[1], quantity.quantity(),
                    quantity.comment()));
        }
        return result;
    }

    private List<ConsumableRequest> consumableRequests(UUID reportId) {
        return consumables(reportId).stream()
                .map(c -> new ConsumableRequest(c.itemId(), c.quantity(), c.comment(), c.timeIndex())).toList();
    }

    private List<MeterRequest> meterRequests(UUID reportId) {
        return db.sql("select asset_id, start_value, end_value from shift_report_meter where report_id = ?").param(reportId)
                .query((rs, n) -> new MeterRequest(rs.getObject("asset_id", UUID.class), rs.getBigDecimal("start_value"),
                        rs.getBigDecimal("end_value")))
                .list();
    }

    // ---------------------------------------------------------------- перевірки

    private void validate(WorkShiftView shift, ShiftReportRequest request) {
        validate(shift, request, true);
    }

    /** checkConsumableCodes — false для правки замовника: журнал інший, витрати — з рапорту як є. */
    private void validate(WorkShiftView shift, ShiftReportRequest request, boolean checkConsumableCodes) {
        Map<String, String> errors = new LinkedHashMap<>();
        Set<UUID> allowed = new HashSet<>(allowedCodes(shift));
        for (int i = 0; i < request.times().size(); i++) {
            TimeEntryRequest time = request.times().get(i);
            String prefix = "times[" + i + "].";
            if (time.startMinute() < 0 || time.startMinute() >= shift.durationMinutes()) {
                errors.put(prefix + "startMinute", "outside_shift");
            }
            if (time.endMinute() <= time.startMinute()) {
                errors.put(prefix + "endMinute", "before_start");
            } else if (time.endMinute() > shift.durationMinutes()) {
                errors.put(prefix + "endMinute", "outside_shift");
            }
            Optional<CodeMeta> code = codeMeta(time.activityCodeId());
            if (code.isEmpty()) {
                errors.put(prefix + "activityCodeId", "not_found");
            } else if (code.get().archived()) {
                errors.put(prefix + "activityCodeId", "archived");
            } else if (!allowed.contains(time.activityCodeId())) {
                errors.put(prefix + "activityCodeId", "not_in_project");
            }
            boolean drilling = code.map(CodeMeta::interval).orElse(false);
            boolean quantity = code.map(CodeMeta::quantity).orElse(false);
            // Код «з реєстру елементів» з елементами в цьому рядку — теж обсяг
            int row = i;
            boolean itemsVolume = code.map(c -> "items".equals(c.kind())).orElse(false) && request.items() != null
                    && request.items().stream().anyMatch(e -> e.timeIndex() != null && e.timeIndex() == row);
            // Задачі проєкту — від імені системи: відповідальний виконавець не бачить задач свердловин (RLS), але пише на них час.
            // Значення — послуга задачі й одиниця її типу (порожньо, якщо задача не про послугу).
            Optional<TaskService> task = time.taskId() == null ? Optional.empty() : asSystem(() -> db.sql("""
                            select t.service_id, st.unit
                            from task t
                                     left join service s on s.id = t.service_id
                                     left join service_type st on st.id = s.service_type_id
                            where t.id = ? and t.project_id = ?
                            """)
                    .params(time.taskId(), shift.projectId())
                    .query((rs, n) -> new TaskService(rs.getObject("service_id", UUID.class), rs.getString("unit")))
                    .optional());
            if (time.taskId() != null && task.isEmpty()) {
                errors.put(prefix + "taskId", "not_found");
            }
            // Обсяг (інтервал — завжди, кількість — зі значенням): задача послуги обов'язкова, розмірність коду —
            // як в одиниці типу послуги
            if (drilling || (quantity && time.volume() != null) || itemsVolume) {
                if (time.taskId() == null) {
                    errors.put(prefix + "taskId", "required");
                } else if (task.isPresent() && task.get().serviceId() == null) {
                    errors.put(prefix + "taskId", "no_service");
                } else if (task.isPresent() && task.get().unit() != null && !itemsVolume
                        && Units.dimension(task.get().unit()).isPresent()
                        && !Units.sameDimension(task.get().unit(), code.get().unit())) {
                    // Елементи (шт) рахуються на будь-якій послузі — зразки на свердловині. Одиниця послуги
                    // без розмірності («замовлення», «год») — як без одиниці: обсяг лише в рапорті, не в прогресі
                    errors.put(prefix + "taskId", "dimension_mismatch");
                }
            }
            DrillIntervalRequest interval = time.interval();
            if (interval != null) {
                if (code.isPresent() && !drilling) {
                    errors.put(prefix + "interval", "not_drilling");
                }
                if (interval.depthFrom().signum() < 0) {
                    errors.put(prefix + "interval.depthFrom", "too_small");
                }
                if (interval.depthTo().compareTo(interval.depthFrom()) <= 0) {
                    errors.put(prefix + "interval.depthTo", "before_from");
                }
                if (interval.coreLength() != null && interval.coreLength().signum() < 0) {
                    errors.put(prefix + "interval.coreLength", "too_small");
                }
                if (drilling) {
                    lineErrors(code.get(), time, prefix + "interval.", errors);
                }
            }
            VolumeRequest volume = time.volume();
            if (volume != null) {
                if (code.isPresent() && !quantity) {
                    errors.put(prefix + "volume", "not_volume");
                }
                if (volume.quantity().signum() <= 0) {
                    errors.put(prefix + "volume.quantity", "too_small");
                }
                if (quantity) {
                    lineErrors(code.get(), time, prefix + "volume.", errors);
                }
            }
        }
        for (int i = 0; i < request.quantities().size(); i++) {
            QuantityRequest quantity = request.quantities().get(i);
            String prefix = "quantities[" + i + "].";
            Optional<String> unit = db.sql("""
                            select coalesce(st.unit, '') from service s join service_type st on st.id = s.service_type_id
                            where s.id = ? and s.project_id = ?
                            """)
                    .params(quantity.serviceId(), shift.projectId()).query(String.class).optional();
            if (unit.isEmpty()) {
                errors.put(prefix + "serviceId", "not_found");
            } else if ("m".equals(unit.get())) {
                errors.put(prefix + "serviceId", "use_intervals");
            }
            if (quantity.quantity().signum() <= 0) {
                errors.put(prefix + "quantity", "too_small");
            }
        }
        for (int i = 0; i < request.consumables().size(); i++) {
            ConsumableRequest consumable = request.consumables().get(i);
            String prefix = "consumables[" + i + "].";
            if (!exists("select 1 from consumable_item where id = ?", consumable.itemId())) {
                errors.put(prefix + "itemId", "not_found");
            } else if (exists("select 1 from consumable_item where id = ? and serial_tracked", consumable.itemId())) {
                // Серійна позиція — лише заміною (номер), не витратою
                errors.put(prefix + "itemId", "serial_item");
            } else if (checkConsumableCodes) {
                // Прив'язана до кодів — лише під рядком з таким кодом; загальна — у розділі «Витрати»
                List<UUID> itemCodes = db.sql("select activity_code_id from consumable_item_code where item_id = ?")
                        .param(consumable.itemId()).query(UUID.class).list();
                Integer row = consumable.timeIndex();
                if (itemCodes.isEmpty()) {
                    if (row != null) {
                        errors.put(prefix + "itemId", "general_item");
                    }
                } else if (row == null) {
                    errors.put(prefix + "itemId", "code_item");
                } else if (row < 0 || row >= request.times().size()) {
                    errors.put(prefix + "timeIndex", "not_found");
                } else if (!itemCodes.contains(request.times().get(row).activityCodeId())) {
                    errors.put(prefix + "itemId", "wrong_code");
                }
            }
            if (consumable.quantity().signum() <= 0) {
                errors.put(prefix + "quantity", "too_small");
            }
        }
        Set<UUID> meterAssets = new HashSet<>(meterAssets(shift.assetId()).keySet());
        Set<UUID> seen = new HashSet<>();
        for (int i = 0; i < request.meters().size(); i++) {
            MeterRequest meter = request.meters().get(i);
            String prefix = "meters[" + i + "].";
            if (!meterAssets.contains(meter.assetId())) {
                errors.put(prefix + "assetId", "not_found");
            } else if (!seen.add(meter.assetId())) {
                errors.put(prefix + "assetId", "duplicate");
            }
            if (meter.startValue().signum() < 0) {
                errors.put(prefix + "startValue", "too_small");
            }
            if (meter.endValue().compareTo(meter.startValue()) < 0) {
                errors.put(prefix + "endValue", "before_start");
            }
        }
        if (request.items() != null) {
            UUID reportId = row(shift.id()).map(ReportRow::id).orElse(null);
            items.validateReport(shift.projectId(), shift.id(), reportId, request.items(), itemRows(request.times()), errors);
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
    }

    /** Поля рядка — тим самим валідатором, що поля обладнання: times[i].volume.fields.diameter. */
    private static void lineErrors(CodeMeta code, TimeEntryRequest time, String prefix, Map<String, String> errors) {
        AttributeValidator.validate(code.fields(), lineInput(time)).errors().forEach((key, error) ->
                errors.putIfAbsent(prefix + (time.interval() != null && INTERVAL_KEYS.contains(key) ? key : "fields." + key),
                        error));
    }

    /** Журнал часу: без проміжків і перекриттів від 0 до тривалості зміни. */
    static List<ReportIssue> timeErrors(List<TimeEntryView> times, int duration) {
        List<ReportIssue> issues = new ArrayList<>();
        if (times.isEmpty()) {
            issues.add(new ReportIssue("time_empty", Map.of()));
            return issues;
        }
        List<TimeEntryView> sorted = times.stream().sorted(Comparator.comparingInt(TimeEntryView::startMinute)).toList();
        int cursor = 0;
        int total = 0;
        for (TimeEntryView time : sorted) {
            if (time.startMinute() > cursor) {
                issues.add(new ReportIssue("time_gap", Map.of("from", String.valueOf(cursor), "to", String.valueOf(time.startMinute()))));
            } else if (time.startMinute() < cursor) {
                issues.add(new ReportIssue("time_overlap", Map.of("from", String.valueOf(time.startMinute()),
                        "to", String.valueOf(Math.min(cursor, time.endMinute())))));
            }
            cursor = Math.max(cursor, time.endMinute());
            total += time.endMinute() - time.startMinute();
        }
        if (cursor < duration) {
            issues.add(new ReportIssue("time_gap", Map.of("from", String.valueOf(cursor), "to", String.valueOf(duration))));
        }
        if (total != duration) {
            issues.add(new ReportIssue("time_total", Map.of("expected", String.valueOf(duration), "actual", String.valueOf(total))));
        }
        return issues;
    }

    private List<ReportIssue> warnings(List<IntervalView> intervals, List<TimeEntryView> times, List<MeterView> meters,
                                       Map<UUID, BigDecimal> lastDepth) {
        List<ReportIssue> warnings = new ArrayList<>();
        Map<UUID, BigDecimal> cursor = new HashMap<>(lastDepth);
        for (IntervalView interval : intervals) {
            BigDecimal expected = cursor.get(interval.serviceId());
            if (expected != null && expected.compareTo(interval.depthFrom()) != 0) {
                warnings.add(new ReportIssue("depth_gap", Map.of("service", interval.serviceCode(),
                        "expected", expected.stripTrailingZeros().toPlainString(),
                        "actual", interval.depthFrom().stripTrailingZeros().toPlainString())));
            }
            cursor.put(interval.serviceId(), interval.depthTo());
            if (interval.recovery() != null && interval.recovery().compareTo(HUNDRED) > 0) {
                warnings.add(new ReportIssue("core_over_100", Map.of("service", interval.serviceCode(),
                        "recovery", interval.recovery().toPlainString())));
            }
        }
        for (MeterView meter : meters) {
            if (meter.previousEnd() != null && meter.startValue() != null
                    && meter.previousEnd().compareTo(meter.startValue()) != 0) {
                warnings.add(new ReportIssue("meter_mismatch", Map.of("asset", meter.assetCode(),
                        "expected", meter.previousEnd().stripTrailingZeros().toPlainString(),
                        "actual", meter.startValue().stripTrailingZeros().toPlainString())));
            }
        }
        // Буріння без інтервалу (розбурювання цементу, без керна) — попередження, не блок
        for (TimeEntryView time : times) {
            if (time.drilling() && time.interval() == null) {
                warnings.add(new ReportIssue("drilling_without_interval", Map.of("from", String.valueOf(time.startMinute()),
                        "to", String.valueOf(time.endMinute()))));
            }
            // Код з обсягом без значення — попередження
            if (("quantity".equals(time.volumeKind()) || "items".equals(time.volumeKind())) && time.volume() == null) {
                warnings.add(new ReportIssue("volume_without_value", Map.of("from", String.valueOf(time.startMinute()),
                        "to", String.valueOf(time.endMinute()), "code", time.activityCode())));
            }
        }
        return warnings;
    }

    /** Сума обсягу за послугою (усі рапорти) понад обсяг за договором — попередження. */
    private List<ReportIssue> overContract(List<TimeEntryView> times) {
        Map<UUID, String> services = new LinkedHashMap<>();
        times.forEach(t -> {
            if (t.volume() != null) {
                services.putIfAbsent(t.volume().serviceId(), t.volume().serviceCode());
            }
        });
        List<ReportIssue> result = new ArrayList<>();
        services.forEach((serviceId, code) -> {
            ServiceProgress progress = volumes.progress(serviceId);
            if (progress.overContract()) {
                result.add(new ReportIssue("over_contract", Map.of("service", code,
                        "contract", progress.contract().toPlainString(), "done", progress.done().toPlainString(),
                        "unit", progress.unit() == null ? "" : progress.unit())));
            }
        });
        return result;
    }

    private static ReportTotals totals(List<TimeEntryView> times, List<IntervalView> intervals,
                                       List<QuantityView> quantities) {
        int billable = 0;
        int nonBillable = 0;
        Map<String, CodeTotal> byCode = new LinkedHashMap<>();
        Map<String, VolumeTotal> volumes = new LinkedHashMap<>();
        for (TimeEntryView time : times) {
            int minutes = time.endMinute() - time.startMinute();
            if (time.billable()) {
                billable += minutes;
            } else {
                nonBillable += minutes;
            }
            CodeTotal current = byCode.get(time.activityCode());
            byCode.put(time.activityCode(), new CodeTotal(time.activityCode(), time.activityName(), time.category(),
                    time.billable(), (current == null ? 0 : current.minutes()) + minutes));
            VolumeView volume = time.volume();
            if (volume != null) {
                addVolume(volumes, volume.serviceId(), volume.serviceCode(), volume.serviceUnit(), volume.serviceQuantity(),
                        minutes);
            }
        }
        BigDecimal meters = BigDecimal.ZERO;
        BigDecimal core = BigDecimal.ZERO;
        for (IntervalView interval : intervals) {
            meters = meters.add(interval.meters());
            if (interval.coreLength() != null) {
                core = core.add(interval.coreLength());
            }
            // Старі інтервали без рядка журналу — метри без часу
            if (!interval.linked()) {
                addVolume(volumes, interval.serviceId(), interval.serviceCode(), "m", interval.meters(), 0);
            }
        }
        // Окрема секція «Обсяги» — в одиниці типу послуги, без часу
        for (QuantityView quantity : quantities) {
            addVolume(volumes, quantity.serviceId(), quantity.serviceCode(), quantity.unit(), quantity.quantity(), 0);
        }
        List<VolumeTotal> volumeTotals = volumes.values().stream()
                .map(v -> new VolumeTotal(v.serviceId(), v.serviceCode(), v.unit(), Units.plain(v.quantity()), v.minutes(),
                        VolumeService.productivity(v.quantity(), v.minutes())))
                .toList();
        return new ReportTotals(billable, nonBillable, new ArrayList<>(byCode.values()), meters, core,
                recovery(core, meters), volumeTotals);
    }

    private static void addVolume(Map<String, VolumeTotal> volumes, UUID serviceId, String serviceCode, String unit,
                                  BigDecimal quantity, long minutes) {
        volumes.merge(serviceId + "|" + unit, new VolumeTotal(serviceId, serviceCode, unit, quantity, minutes, null),
                (a, b) -> new VolumeTotal(a.serviceId(), a.serviceCode(), a.unit(), a.quantity().add(b.quantity()),
                        a.minutes() + b.minutes(), null));
    }

    private static BigDecimal recovery(BigDecimal core, BigDecimal meters) {
        if (core == null || meters.signum() == 0) {
            return null;
        }
        return core.multiply(HUNDRED).divide(meters, 1, RoundingMode.HALF_UP);
    }

    // ---------------------------------------------------------------- дані

    private Optional<ReportRow> row(UUID shiftId) {
        return db.sql("""
                        select r.id, r.status, r.notes, r.version, r.submitted_at, u.full_name, r.accepted_at, r.correction_id
                        from shift_report r left join app_user u on u.id = r.submitted_by
                        where r.shift_id = ?
                        """)
                .param(shiftId)
                .query((rs, n) -> new ReportRow(rs.getObject("id", UUID.class), rs.getString("status"), rs.getString("notes"),
                        rs.getInt("version"), rs.getObject("submitted_at", OffsetDateTime.class), rs.getString("full_name"),
                        rs.getObject("accepted_at", OffsetDateTime.class), rs.getObject("correction_id", UUID.class)))
                .optional();
    }

    private List<TimeEntryView> times(UUID reportId) {
        Map<UUID, VolumeRow> byTime = new HashMap<>();
        volumeRows(reportId).forEach(r -> {
            if (r.timeId() != null) {
                byTime.put(r.timeId(), r);
            }
        });
        return asSystem(() -> db.sql("""
                        select r.id, r.start_minute, r.end_minute, r.activity_code_id, ac.code, ac.name, ac.category,
                               ac.billable, ac.volume_kind, ac.unit, r.task_id, t.number, t.title, r.comment
                        from shift_report_time r
                                 join activity_code ac on ac.id = r.activity_code_id
                                 left join task t on t.id = r.task_id
                        where r.report_id = ?
                        order by r.start_minute, r.sort_order
                        """)
                .param(reportId)
                .query((rs, n) -> {
                    VolumeRow volume = byTime.get(rs.getObject("id", UUID.class));
                    return new TimeEntryView(rs.getInt("start_minute"), rs.getInt("end_minute"),
                            rs.getObject("activity_code_id", UUID.class), rs.getString("code"),
                            json.readValue(rs.getString("name"), NAME), rs.getString("category"), rs.getBoolean("billable"),
                            "interval".equals(rs.getString("volume_kind")), rs.getString("volume_kind"), rs.getString("unit"),
                            rs.getObject("task_id", UUID.class),
                            rs.getObject("number") == null ? null : rs.getLong("number"), rs.getString("title"),
                            rs.getString("comment"), volume == null ? null : volume.interval(),
                            volume == null ? null : volume.volume());
                })
                .list());
    }

    /** Усі інтервали рапорту: за часом рядка журналу, старі (без рядка) — у кінці. */
    private List<IntervalView> intervals(UUID reportId) {
        return volumeRows(reportId).stream().map(VolumeRow::interval).filter(java.util.Objects::nonNull).toList();
    }

    /** Обсяги рядків рапорту (інтервали й кількості); quantity — у базовій одиниці, старі інтервали — метри. */
    private List<VolumeRow> volumeRows(UUID reportId) {
        return db.sql("""
                        select v.time_id, v.kind, v.service_id, s.code, st.unit as service_unit, coalesce(ac.unit, 'm') as code_unit,
                               v.quantity, v.depth_from, v.depth_to, v.fields, v.comment
                        from shift_report_volume v
                                 join service s on s.id = v.service_id
                                 join service_type st on st.id = s.service_type_id
                                 left join shift_report_time t on t.id = v.time_id
                                 left join activity_code ac on ac.id = t.activity_code_id
                        where v.report_id = ?
                        order by t.start_minute nulls last, v.sort_order
                        """)
                .param(reportId)
                .query((rs, n) -> {
                    UUID timeId = rs.getObject("time_id", UUID.class);
                    UUID serviceId = rs.getObject("service_id", UUID.class);
                    String serviceCode = rs.getString("code");
                    Map<String, Object> fields = json.readValue(rs.getString("fields"), VALUES);
                    IntervalView interval = null;
                    if ("interval".equals(rs.getString("kind"))) {
                        BigDecimal from = rs.getBigDecimal("depth_from");
                        BigDecimal to = rs.getBigDecimal("depth_to");
                        BigDecimal meters = to.subtract(from);
                        BigDecimal core = decimal(fields.get("coreLength"));
                        Object size = fields.get("coreSize");
                        interval = new IntervalView(timeId != null, serviceId, serviceCode, from, to, meters,
                                size == null ? null : size.toString(), core, recovery(core, meters), rs.getString("comment"));
                    }
                    VolumeView volume = volumeView(serviceId, serviceCode, rs.getString("service_unit"),
                            rs.getString("code_unit"), rs.getBigDecimal("quantity"), fields, rs.getString("comment"));
                    return new VolumeRow(timeId, interval, volume);
                })
                .list();
    }

    private static BigDecimal decimal(Object value) {
        return value == null ? null : new BigDecimal(value.toString());
    }

    private List<QuantityView> quantities(UUID reportId) {
        return db.sql("""
                        select q.service_id, s.code, st.unit, q.quantity, q.comment
                        from shift_report_quantity q
                                 join service s on s.id = q.service_id
                                 join service_type st on st.id = s.service_type_id
                        where q.report_id = ?
                        order by q.sort_order
                        """)
                .param(reportId)
                .query((rs, n) -> new QuantityView(rs.getObject("service_id", UUID.class), rs.getString("code"),
                        rs.getString("unit"), rs.getBigDecimal("quantity"), rs.getString("comment")))
                .list();
    }

    private List<ConsumableView> consumables(UUID reportId) {
        return db.sql("""
                        select c.item_id, i.code, i.name, i.unit, c.quantity, c.comment, c.time_index
                        from shift_report_consumable c join consumable_item i on i.id = c.item_id
                        where c.report_id = ?
                        order by c.sort_order
                        """)
                .param(reportId)
                .query((rs, n) -> new ConsumableView(rs.getObject("item_id", UUID.class), rs.getString("code"),
                        json.readValue(rs.getString("name"), NAME), rs.getString("unit"), rs.getBigDecimal("quantity"),
                        rs.getString("comment"), rs.getObject("time_index", Integer.class)))
                .list();
    }

    /** Лічильники бурової й вкладеного обладнання: збережені значення або початок = кінець попередньої зміни. */
    private List<MeterView> meters(WorkShiftView shift, UUID reportId) {
        Map<UUID, String> assets = meterAssets(shift.assetId());
        Map<UUID, BigDecimal[]> saved = new HashMap<>();
        if (reportId != null) {
            db.sql("select asset_id, start_value, end_value from shift_report_meter where report_id = ?").param(reportId)
                    .query((rs, n) -> saved.put(rs.getObject("asset_id", UUID.class),
                            new BigDecimal[] {rs.getBigDecimal("start_value"), rs.getBigDecimal("end_value")}))
                    .list();
        }
        List<MeterView> result = new ArrayList<>();
        Map<UUID, BigDecimal> current = currentEngineHours(assets.keySet());
        for (Map.Entry<UUID, String> asset : assets.entrySet()) {
            // Від імені системи: попередня зміна могла бути іншої бригади
            BigDecimal previous = asSystem(() -> db.sql("""
                            select m.end_value
                            from shift_report_meter m
                                     join shift_report r on r.id = m.report_id
                                     join work_shift s on s.id = r.shift_id
                            where m.asset_id = ? and s.starts_at < ?
                            order by s.starts_at desc
                            limit 1
                            """)
                    .params(asset.getKey(), shift.startsAt()).query(BigDecimal.class).optional().orElse(null));
            // «Початок» — поточні мотогодини обладнання (картка), інакше кінець попереднього рапорту
            BigDecimal expected = current.getOrDefault(asset.getKey(), previous);
            BigDecimal[] values = saved.get(asset.getKey());
            result.add(new MeterView(asset.getKey(), asset.getValue(), values != null ? values[0] : expected,
                    values != null ? values[1] : null, values != null ? previous : expected));
        }
        return result;
    }

    /** Мотогодини з картки обладнання (поле engineHours, якщо воно є в типі й заповнене). */
    private Map<UUID, BigDecimal> currentEngineHours(java.util.Collection<UUID> assetIds) {
        Map<UUID, BigDecimal> result = new HashMap<>();
        if (assetIds.isEmpty()) {
            return result;
        }
        db.sql("""
                        select a.id, a.attributes ->> 'engineHours' as hours
                        from asset a join asset_type t on t.id = a.asset_type_id
                        where a.id in (:ids)
                          and exists (select 1 from jsonb_array_elements(t.fields) f where f ->> 'key' = 'engineHours')
                          and a.attributes ->> 'engineHours' is not null
                        """)
                .param("ids", List.copyOf(assetIds))
                .query((rs, n) -> {
                    try {
                        result.put(rs.getObject("id", UUID.class), new BigDecimal(rs.getString("hours")));
                    } catch (NumberFormatException e) {
                        // не число — як без поля
                    }
                    return null;
                })
                .list();
        return result;
    }

    private Map<UUID, String> meterAssets(UUID rigId) {
        Map<UUID, String> assets = new LinkedHashMap<>();
        db.sql("""
                        select id, code from asset
                        where (id = ? or parent_id = ?) and archived_at is null
                        order by parent_id nulls first, code
                        """)
                .params(rigId, rigId)
                .query((rs, n) -> assets.put(rs.getObject("id", UUID.class), rs.getString("code")))
                .list();
        return assets;
    }

    /** Останнє «до» по кожній свердловині з рапортів попередніх змін (будь-якої бурової). */
    private Map<UUID, BigDecimal> lastDepths(WorkShiftView shift) {
        Map<UUID, BigDecimal> result = new HashMap<>();
        // Від імені системи: бурильник бачить лише зміни своєї бригади, а «до» могла пробурити інша зміна
        asSystem(() -> db.sql("""
                        select distinct on (i.service_id) i.service_id, i.depth_to as depth
                        from shift_report_volume i
                                 join shift_report r on r.id = i.report_id
                                 join work_shift s on s.id = r.shift_id
                                 left join shift_report_time t on t.id = i.time_id
                        where s.project_id = ? and s.starts_at < ? and i.kind = 'interval'
                        order by i.service_id, s.starts_at desc, t.start_minute desc nulls last, i.sort_order desc
                        """)
                .params(shift.projectId(), shift.startsAt())
                .query((rs, n) -> result.put(rs.getObject("service_id", UUID.class), rs.getBigDecimal("depth")))
                .list());
        return result;
    }

    /**
     * Новий рапорт: спершу свердловини з плану бурової на дату зміни (задачі послуг на цій буровій,
     * календар) — з цією задачею, далі — з попереднього рапорту цієї бурової, що ще не завершені; «від» —
     * останнє «до».
     */
    private List<IntervalStart> prefill(WorkShiftView shift, Map<UUID, BigDecimal> lastDepth) {
        // Від імені системи: попередня зміна бурової могла бути іншої бригади
        return asSystem(() -> {
            Map<UUID, IntervalStart> previous = new LinkedHashMap<>();
            db.sql("""
                            select distinct on (i.service_id) i.service_id, sv.code, coalesce(t.task_id, sv.main_task_id) as task_id
                            from shift_report_volume i
                                     join service sv on sv.id = i.service_id
                                     left join shift_report_time t on t.id = i.time_id
                            where sv.status in ('planned', 'in_progress') and i.kind = 'interval'
                              and i.report_id = (select r.id from shift_report r join work_shift s on s.id = r.shift_id
                                                 where s.asset_id = ? and s.starts_at < ?
                                                   and exists (select 1 from shift_report_volume x
                                                               where x.report_id = r.id and x.kind = 'interval')
                                                 order by s.starts_at desc limit 1)
                            """)
                    .params(shift.assetId(), shift.startsAt())
                    .query((rs, n) -> {
                        UUID service = rs.getObject("service_id", UUID.class);
                        return previous.put(service, new IntervalStart(service, rs.getString("code"),
                                lastDepth.getOrDefault(service, BigDecimal.ZERO), rs.getObject("task_id", UUID.class)));
                    })
                    .list();
            Map<UUID, IntervalStart> result = new LinkedHashMap<>();
            db.sql("""
                            select sv.id as service_id, sv.code, t.id as task_id
                            from task t
                                     join service sv on sv.id = t.service_id
                            where t.asset_id = ? and ? between t.planned_start and coalesce(t.planned_end, t.planned_start)
                              and t.status_category not in ('done', 'cancelled')
                              and sv.status in ('planned', 'in_progress')
                            order by t.planned_start, sv.code
                            """)
                    .params(shift.assetId(), shift.date())
                    .query((rs, n) -> {
                        UUID service = rs.getObject("service_id", UUID.class);
                        // Задача — та, що запланована на цю бурову (календар)
                        return result.putIfAbsent(service, new IntervalStart(service, rs.getString("code"),
                                lastDepth.getOrDefault(service, BigDecimal.ZERO), rs.getObject("task_id", UUID.class)));
                    })
                    .list();
            previous.forEach(result::putIfAbsent);
            return new ArrayList<>(result.values());
        });
    }

    private void insertRows(UUID companyId, UUID reportId, ShiftReportRequest request) {
        for (int i = 0; i < request.times().size(); i++) {
            TimeEntryRequest time = request.times().get(i);
            UUID timeId = db.sql("""
                            insert into shift_report_time (company_id, report_id, start_minute, end_minute, activity_code_id,
                                                           task_id, comment, sort_order)
                            values (?, ?, ?, ?, ?, ?, ?, ?)
                            returning id
                            """)
                    .params(companyId, reportId, time.startMinute(), time.endMinute(), time.activityCodeId(), time.taskId(),
                            blankToNull(time.comment()), i)
                    .query(UUID.class).single();
            DrillIntervalRequest interval = time.interval();
            VolumeRequest volume = time.volume();
            if (interval == null && volume == null) {
                continue;
            }
            CodeMeta code = codeMeta(time.activityCodeId()).orElseThrow();
            String fields = json.writeValueAsString(lineValues(code, time));
            // Послуга — із задачі рядка (перевірено у validate); від імені системи, як і задачі в журналі
            UUID serviceId = asSystem(() -> db.sql("select service_id from task where id = ?").param(time.taskId())
                    .query(UUID.class).single());
            if (interval != null) {
                db.sql("""
                                insert into shift_report_volume (company_id, report_id, time_id, service_id, kind, quantity,
                                                                 depth_from, depth_to, fields, comment, sort_order)
                                values (?, ?, ?, ?, 'interval', ?, ?, ?, cast(? as jsonb), ?, ?)
                                """)
                        .params(companyId, reportId, timeId, serviceId, interval.depthTo().subtract(interval.depthFrom()),
                                interval.depthFrom(), interval.depthTo(), fields, blankToNull(interval.comment()), i)
                        .update();
            } else {
                db.sql("""
                                insert into shift_report_volume (company_id, report_id, time_id, service_id, kind, quantity,
                                                                 fields, comment, sort_order)
                                values (?, ?, ?, ?, 'quantity', ?, cast(? as jsonb), ?, ?)
                                """)
                        .params(companyId, reportId, timeId, serviceId, Units.toBase(code.unit(), volume.quantity()), fields,
                                blankToNull(volume.comment()), i)
                        .update();
            }
        }
        for (int i = 0; i < request.quantities().size(); i++) {
            QuantityRequest quantity = request.quantities().get(i);
            db.sql("""
                            insert into shift_report_quantity (company_id, report_id, service_id, quantity, comment, sort_order)
                            values (?, ?, ?, ?, ?, ?)
                            """)
                    .params(companyId, reportId, quantity.serviceId(), quantity.quantity(), blankToNull(quantity.comment()), i)
                    .update();
        }
        for (int i = 0; i < request.consumables().size(); i++) {
            ConsumableRequest consumable = request.consumables().get(i);
            db.sql("""
                            insert into shift_report_consumable (company_id, report_id, item_id, quantity, comment, sort_order,
                                                                 time_index)
                            values (?, ?, ?, ?, ?, ?, ?)
                            """)
                    .params(companyId, reportId, consumable.itemId(), consumable.quantity(),
                            blankToNull(consumable.comment()), i, consumable.timeIndex())
                    .update();
        }
        for (MeterRequest meter : request.meters()) {
            db.sql("""
                            insert into shift_report_meter (company_id, report_id, asset_id, start_value, end_value)
                            values (?, ?, ?, ?, ?)
                            """)
                    .params(companyId, reportId, meter.assetId(), meter.startValue(), meter.endValue()).update();
        }
        // «Кінець» — у мотогодини обладнання одразу при збереженні
        updateEngineHours(reportId);
    }

    /** Інтервали зі старої правки замовника (до V25) — без рядка часу. */
    private void insertLegacyIntervals(UUID companyId, UUID reportId, List<IntervalRequest> intervals) {
        for (int i = 0; i < intervals.size(); i++) {
            IntervalRequest interval = intervals.get(i);
            Map<String, Object> fields = new LinkedHashMap<>();
            if (interval.coreSize() != null && !interval.coreSize().isBlank()) {
                fields.put("coreSize", interval.coreSize().trim());
            }
            if (interval.coreLength() != null) {
                fields.put("coreLength", interval.coreLength());
            }
            db.sql("""
                            insert into shift_report_volume (company_id, report_id, service_id, kind, quantity, depth_from,
                                                             depth_to, fields, comment, sort_order)
                            values (?, ?, ?, 'interval', ?, ?, ?, cast(? as jsonb), ?, ?)
                            """)
                    .params(companyId, reportId, interval.serviceId(), interval.depthTo().subtract(interval.depthFrom()),
                            interval.depthFrom(), interval.depthTo(), json.writeValueAsString(fields),
                            blankToNull(interval.comment()), 1000 + i)
                    .update();
        }
    }

    private static List<ItemService.ReportRow> itemRows(List<TimeEntryRequest> times) {
        return times.stream().map(t -> new ItemService.ReportRow(t.taskId(), t.startMinute())).toList();
    }

    /**
     * Обсяг рядків з кодом «з реєстру елементів»: кількість елементів, створених (код без статусу) або
     * переведених у статус коду в цьому рядку; лише на задачі послуги.
     */
    private void insertItemVolumes(UUID companyId, UUID reportId, List<TimeEntryRequest> times) {
        List<ItemService.ReportLink> links = items.reportLinks(reportId);
        if (links.isEmpty()) {
            return;
        }
        for (int i = 0; i < times.size(); i++) {
            TimeEntryRequest time = times.get(i);
            int index = i;
            Object[] code = db.sql("select volume_kind, item_type_id, item_status from activity_code where id = ?")
                    .param(time.activityCodeId())
                    .query((rs, n) -> new Object[] {rs.getString("volume_kind"), rs.getObject("item_type_id", UUID.class),
                            rs.getString("item_status")})
                    .optional().orElse(null);
            if (code == null || !"items".equals(code[0]) || code[1] == null || time.taskId() == null) {
                continue;
            }
            long count = links.stream()
                    .filter(l -> l.timeIndex() != null && l.timeIndex() == index && code[1].equals(l.typeId())
                            && (code[2] == null ? "create".equals(l.action()) : code[2].equals(l.statusTo())))
                    .count();
            if (count == 0) {
                continue;
            }
            UUID serviceId = asSystem(() -> db.sql("select service_id from task where id = ?").param(time.taskId())
                    .query(UUID.class).optional().orElse(null));
            UUID timeId = db.sql("select id from shift_report_time where report_id = ? and sort_order = ?")
                    .params(reportId, i).query(UUID.class).optional().orElse(null);
            if (serviceId == null || timeId == null) {
                continue;
            }
            db.sql("""
                            insert into shift_report_volume (company_id, report_id, time_id, service_id, kind, quantity, fields,
                                                             sort_order)
                            values (?, ?, ?, ?, 'items', ?, '{}', ?)
                            """)
                    .params(companyId, reportId, timeId, serviceId, BigDecimal.valueOf(count), i).update();
        }
    }

    /**
     * «Кінець» лічильника рапорту — у поле engineHours обладнання (якщо воно є в типі), коли це рапорт останньої
     * зміни з лічильником цього обладнання: правка старого рапорту не збиває поточні мотогодини. Від імені системи —
     * пізніші зміни могла вести інша бригада.
     */
    private void updateEngineHours(UUID reportId) {
        asSystem(() -> db.sql("""
                        update asset a
                        set attributes = jsonb_set(a.attributes, '{engineHours}', to_jsonb(m.end_value)),
                            version    = a.version + 1,
                            updated_at = now()
                        from shift_report_meter m
                                 join shift_report r on r.id = m.report_id
                                 join work_shift s on s.id = r.shift_id,
                             asset_type t
                        where m.report_id = ?
                          and m.end_value is not null
                          and a.id = m.asset_id
                          and t.id = a.asset_type_id
                          and exists (select 1 from jsonb_array_elements(t.fields) f where f ->> 'key' = 'engineHours')
                          and (a.attributes ->> 'engineHours') is distinct from m.end_value::text
                          and not exists (select 1
                                          from shift_report_meter m2
                                                   join shift_report r2 on r2.id = m2.report_id
                                                   join work_shift s2 on s2.id = r2.shift_id
                                          where m2.asset_id = m.asset_id and s2.starts_at > s.starts_at)
                        """)
                .param(reportId).update());
    }

    /**
     * Коди, які можна обрати в рапорті: коди проєкту + коди, уже збережені в цьому рапорті (код могли
     * прибрати з проєкту — старі рядки лишаються).
     */
    private List<UUID> allowedCodes(WorkShiftView shift) {
        return db.sql("""
                        select activity_code_id from project_activity_code where project_id = ?
                        union
                        select t.activity_code_id from shift_report_time t join shift_report r on r.id = t.report_id
                        where r.shift_id = ?
                        """)
                .params(shift.projectId(), shift.id()).query(UUID.class).list();
    }

    /** Задача рапорту ↔ задачі з журналу часу (свердловини, бурова на проєкті). */
    private void syncTaskLinks(UUID shiftId, UUID reportId) {
        List<UUID> taskIds = db.sql("select distinct task_id from shift_report_time where report_id = ? and task_id is not null")
                .param(reportId).query(UUID.class).list();
        reportTaskId(shiftId).ifPresent(task -> tasks.syncReportLinks(task, taskIds));
        // Робота по задачі послуги почалась — «Нова» → «В роботі» (головна задача веде й послугу)
        tasks.startServiceTasks(taskIds);
    }

    private Optional<UUID> reportTaskId(UUID shiftId) {
        return db.sql("""
                        select t.id from task t join task_type tt on tt.id = t.task_type_id
                        where t.work_shift_id = ? and tt.code = ?
                        order by t.number limit 1
                        """)
                .params(shiftId, REPORT_TASK_TYPE).query(UUID.class).optional();
    }

    private void requireEditor(ProjectView project, UUID shiftId) {
        if (manage() || roles.isSupervisor(project)) {
            return;
        }
        UUID user = currentUserId();
        boolean assignee = reportTaskId(shiftId).flatMap(tasks::find)
                .map(t -> user != null && user.equals(t.assigneeId())).orElse(false);
        if (!assignee) {
            throw forbidden();
        }
    }

    /**
     * Задачі для журналу часу: відкриті задачі проєкту (крім задач змін) і ті, що вже є в рапорті. Від імені
     * системи — відповідальний виконавець заповнює рапорт, не бачачи всіх задач проєкту.
     */
    private List<ReportTaskOption> taskOptions(UUID projectId, List<TimeEntryView> times) {
        Set<UUID> used = new HashSet<>();
        times.forEach(t -> {
            if (t.taskId() != null) {
                used.add(t.taskId());
            }
        });
        return asSystem(() -> db.sql("""
                        select t.id, t.number, t.title, t.status_category, t.service_id, s.code, st.unit
                        from task t
                                 left join service s on s.id = t.service_id
                                 left join service_type st on st.id = s.service_type_id
                        where t.project_id = ? and t.work_shift_id is null
                        order by t.number
                        """)
                .param(projectId)
                .query((rs, n) -> new ReportTaskOption(rs.getObject("id", UUID.class), rs.getLong("number"),
                        rs.getString("title"), rs.getString("status_category"), rs.getObject("service_id", UUID.class),
                        rs.getString("code"), rs.getString("unit")))
                .list().stream()
                .filter(o -> "new".equals(o.statusCategory()) || "active".equals(o.statusCategory()) || used.contains(o.id()))
                .toList());
    }

    /** Від імені системи (app.system у межах транзакції), попереднє значення відновлюється. */
    private <T> T asSystem(java.util.function.Supplier<T> action) {
        String previous = db.sql("select coalesce(current_setting('app.system', true), '')").query(String.class).single();
        db.sql("select set_config('app.system', 'on', true)").query(String.class).single();
        try {
            return action.get();
        } finally {
            db.sql("select set_config('app.system', ?, true)").param(previous).query(String.class).single();
        }
    }

    private boolean exists(String sql, Object... params) {
        return db.sql("select exists (" + sql + ")").params(params).query(Boolean.class).single();
    }

    private static boolean hasAuthority(String code) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getAuthorities().stream().anyMatch(a -> code.equals(a.getAuthority()));
    }

    private static boolean manage() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            return false;
        }
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            if ("project.manage".equals(authority.getAuthority())) {
                return true;
            }
        }
        return false;
    }

    private ProjectView openProject(UUID projectId) {
        ProjectView project = projects.get(projectId);
        if ("closed".equals(project.status())) {
            throw ApiException.conflict("project_closed");
        }
        return project;
    }

    private static ApiException forbidden() {
        return new ApiException(HttpStatus.FORBIDDEN, "forbidden", Map.of());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static UUID currentUserId() {
        return TenantContext.current().map(TenantContext.Tenant::userId).orElse(null);
    }
}
