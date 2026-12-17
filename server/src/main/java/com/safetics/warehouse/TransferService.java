package com.safetics.warehouse;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.safetics.core.audit.AuditService;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;
import com.safetics.projects.ProjectService;
import com.safetics.tasks.TaskWorkflow;
import com.safetics.warehouse.WarehouseDtos.ReceiveLine;
import com.safetics.warehouse.WarehouseDtos.ReceiveRequest;
import com.safetics.warehouse.WarehouseDtos.SupplyLine;
import com.safetics.warehouse.WarehouseDtos.SupplyLineView;
import com.safetics.warehouse.WarehouseDtos.SupplyRequestCreate;
import com.safetics.warehouse.WarehouseDtos.SupplyRequestView;
import com.safetics.warehouse.WarehouseDtos.TransferLine;
import com.safetics.warehouse.WarehouseDtos.TransferLineView;
import com.safetics.warehouse.WarehouseDtos.TransferRequest;
import com.safetics.warehouse.WarehouseDtos.TransferView;
import com.safetics.warehouse.WarehouseDtos.WarehouseView;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Переміщення склад → склад і заявки на постачання. Відправлено — мінус на складі-відправнику (transfer_out),
 * у залишках отримувача — «в дорозі»; отримано — плюс отримане (transfer_in), розбіжність з причиною — задача
 * менеджеру проєкту; скасовано до отримання — сторно відправлення. Заявка виконується переміщенням або
 * надходженням з requestId; отримане зараховується в рядки заявки.
 */
@Service
public class TransferService {

    private static final TypeReference<Map<String, String>> NAMES = new TypeReference<>() {
    };
    /** Склад видно: центральний або склад видимого проєкту. */
    private static final String VISIBLE = "(%1$s.project_id is null or exists (select 1 from project vp where vp.id = %1$s.project_id))";

    private final JdbcClient db;
    private final JsonMapper json;
    private final StockService stock;
    private final ProjectService projects;
    private final TaskWorkflow tasks;
    private final AuditService audit;
    private final SerialService serials;

    public TransferService(JdbcClient db, JsonMapper json, StockService stock, ProjectService projects, TaskWorkflow tasks,
                           AuditService audit, SerialService serials) {
        this.serials = serials;
        this.db = db;
        this.json = json;
        this.stock = stock;
        this.projects = projects;
        this.tasks = tasks;
        this.audit = audit;
    }

    // ---------------------------------------------------------------- переміщення

    public List<TransferView> transfers(String status) {
        return transfers(status, null);
    }

    /** projectId — зі складів проєкту або на них. */
    public List<TransferView> transfers(String status, UUID projectId) {
        StringBuilder sql = new StringBuilder(TRANSFER_SELECT + " where (" + VISIBLE.formatted("fw") + " or "
                + VISIBLE.formatted("tw") + ")");
        List<Object> params = new ArrayList<>();
        if (projectId != null) {
            sql.append(" and (fw.project_id = ? or tw.project_id = ?)");
            params.add(projectId);
            params.add(projectId);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" and t.status = ?");
            params.add(status);
        }
        sql.append(" order by t.number desc limit 500");
        return db.sql(sql.toString()).params(params).query(this::transferRow).list().stream().map(this::withLines).toList();
    }

    public TransferView transfer(UUID id) {
        return db.sql(TRANSFER_SELECT + " where t.id = ?").param(id).query(this::transferRow).optional().map(this::withLines)
                .orElseThrow(ApiException::notFound);
    }

    @Transactional
    public TransferView send(TransferRequest request) {
        WarehouseView from = stock.openWarehouseForUse(request.fromWarehouseId());
        WarehouseView to;
        try {
            to = stock.openWarehouseForUse(request.toWarehouseId());
        } catch (ApiException e) {
            throw ApiException.validation("toWarehouseId", "not_found");
        }
        if (from.id().equals(to.id())) {
            throw ApiException.validation("toWarehouseId", "same_warehouse");
        }
        checkLines(request.lines().stream().map(l -> Map.entry(l.itemId(), l.quantity())).toList());
        if (request.requestId() != null) {
            openRequest(request.requestId());
        }
        stock.checkOwner(request.ownerCustomerId());
        Map<String, String> serialErrors = new LinkedHashMap<>();
        java.util.Set<UUID> items = new java.util.HashSet<>();
        for (int i = 0; i < request.lines().size(); i++) {
            TransferLine line = request.lines().get(i);
            if (!items.add(line.itemId())) {
                serialErrors.put("lines[" + i + "].itemId", "duplicate");
            } else if (serials.serialItem(line.itemId())) {
                serials.validateTransfer(from.id(), line.itemId(), request.ownerCustomerId(), line.serials(), line.quantity(),
                        "lines[" + i + "].", serialErrors);
            }
        }
        if (!serialErrors.isEmpty()) {
            throw ApiException.validation(serialErrors);
        }
        int number = next("stock_transfer");
        UUID id = db.sql("""
                        insert into stock_transfer (company_id, number, from_warehouse_id, to_warehouse_id, sent_on, expected_on,
                                                    comment, request_id, owner_customer_id, created_by)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                        """)
                .params(TenantContext.requireCompanyId(), number, from.id(), to.id(), request.sentOn(), request.expectedOn(),
                        blank(request.comment()), request.requestId(), request.ownerCustomerId(), userId())
                .query(UUID.class).single();
        for (int i = 0; i < request.lines().size(); i++) {
            TransferLine line = request.lines().get(i);
            db.sql("insert into stock_transfer_line (company_id, transfer_id, item_id, quantity, sort_order) values (?, ?, ?, ?, ?)")
                    .params(TenantContext.requireCompanyId(), id, line.itemId(), line.quantity(), i).update();
            stock.insert(from.id(), line.itemId(), line.quantity().negate(), "transfer_out", request.sentOn(), null, null, false,
                    null, null, null, id, null, request.ownerCustomerId());
            if (serials.serialItem(line.itemId())) {
                serials.transferOut(id, from.id(), line.serials(), request.sentOn());
            }
        }
        if (request.requestId() != null) {
            db.sql("update supply_request set status = 'in_progress', updated_at = now() where id = ? and status = 'created'")
                    .param(request.requestId()).update();
            syncRequestTask(request.requestId());
        }
        audit.record("stock_transfer", id, "send", Map.of("number", number, "from", from.name(), "to", to.name()));
        return transfer(id);
    }

    @Transactional
    public TransferView receive(UUID id, ReceiveRequest request) {
        TransferView transfer = transfer(id);
        if (!"sent".equals(transfer.status())) {
            throw ApiException.conflict("transfer_not_sent");
        }
        Map<UUID, ReceiveLine> byItem = new LinkedHashMap<>();
        for (ReceiveLine line : request.lines()) {
            byItem.put(line.itemId(), line);
        }
        Map<String, String> errors = new LinkedHashMap<>();
        for (int i = 0; i < transfer.lines().size(); i++) {
            TransferLineView line = transfer.lines().get(i);
            ReceiveLine got = byItem.get(line.itemId());
            if (got == null) {
                errors.put("lines[" + i + "].received", "required");
            } else if (got.received().signum() < 0) {
                errors.put("lines[" + i + "].received", "too_small");
            } else if (!line.serials().isEmpty() && (got.serials() == null
                    || !serials.inTransit(id, line.itemId()).containsAll(new java.util.HashSet<>(got.serials()))
                    || new java.util.HashSet<>(got.serials()).size() != got.received().intValue()
                    || got.received().compareTo(BigDecimal.valueOf(got.received().intValue())) != 0)) {
                errors.put("lines[" + i + "].serials", "serial_count");
            } else if (got.received().compareTo(line.quantity()) != 0 && blank(got.reason()) == null) {
                errors.put("lines[" + i + "].reason", "required");
            }
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        Map<UUID, BigDecimal> received = new LinkedHashMap<>();
        StringBuilder discrepancy = new StringBuilder();
        String lang = "uk";
        for (TransferLineView line : transfer.lines()) {
            ReceiveLine got = byItem.get(line.itemId());
            db.sql("update stock_transfer_line set received = ?, reason = ? where transfer_id = ? and item_id = ?")
                    .params(got.received(), blank(got.reason()), id, line.itemId()).update();
            if (!line.serials().isEmpty()) {
                serials.transferIn(id, line.itemId(), transfer.toWarehouseId(), got.serials(), request.receivedOn(), blank(got.reason()));
            }
            if (got.received().signum() > 0) {
                stock.insert(transfer.toWarehouseId(), line.itemId(), got.received(), "transfer_in", request.receivedOn(), null,
                        null, false, null, null, null, id, null, transfer.ownerCustomerId());
                received.merge(line.itemId(), got.received(), BigDecimal::add);
            }
            if (got.received().compareTo(line.quantity()) != 0) {
                discrepancy.append(name(line.itemName(), lang)).append(": відправлено ").append(line.quantity().stripTrailingZeros()
                        .toPlainString()).append(' ').append(line.unit()).append(", отримано ")
                        .append(got.received().stripTrailingZeros().toPlainString()).append(' ').append(line.unit())
                        .append(" — ").append(got.reason().trim()).append('\n');
            }
        }
        db.sql("""
                        update stock_transfer set status = 'received', received_on = ?, received_by = ?, updated_at = now()
                        where id = ?
                        """)
                .params(request.receivedOn(), userId(), id).update();
        if (transfer.requestId() != null) {
            stock.addReceived(transfer.requestId(), received);
            syncRequestTask(transfer.requestId());
        }
        if (!discrepancy.isEmpty()) {
            Optional<UUID> project = db.sql("""
                            select coalesce(tw.project_id, fw.project_id)
                            from stock_transfer t join warehouse tw on tw.id = t.to_warehouse_id join warehouse fw on fw.id = t.from_warehouse_id
                            where t.id = ?
                            """)
                    .param(id).query(UUID.class).optional();
            if (project.isPresent() && project.get() != null) {
                String title = "Розбіжність при отриманні переміщення №" + transfer.number() + " (" + transfer.fromWarehouseName()
                        + " → " + transfer.toWarehouseName() + ")";
                tasks.createManagerTask(projects.get(project.get()), "general", title, discrepancy.toString().trim())
                        .ifPresent(task -> db.sql("update stock_transfer set discrepancy_task_id = ? where id = ?")
                                .params(task, id).update());
            }
        }
        audit.record("stock_transfer", id, "receive", Map.of("number", transfer.number(), "discrepancy", !discrepancy.isEmpty()));
        return transfer(id);
    }

    @Transactional
    public TransferView cancel(UUID id) {
        TransferView transfer = transfer(id);
        if (!"sent".equals(transfer.status())) {
            throw ApiException.conflict("transfer_not_sent");
        }
        for (TransferLineView line : transfer.lines()) {
            stock.insert(transfer.fromWarehouseId(), line.itemId(), line.quantity(), "transfer_out", LocalDate.now(), null, null, true,
                    null, null, null, id, null, transfer.ownerCustomerId());
        }
        serials.transferCancel(id, LocalDate.now());
        db.sql("update stock_transfer set status = 'cancelled', updated_at = now() where id = ?").param(id).update();
        audit.record("stock_transfer", id, "cancel", Map.of("number", transfer.number()));
        return transfer(id);
    }

    // ---------------------------------------------------------------- заявки

    public List<SupplyRequestView> requests(String status) {
        return requests(status, null);
    }

    public List<SupplyRequestView> requests(String status, UUID projectId) {
        StringBuilder sql = new StringBuilder(REQUEST_SELECT + " where " + VISIBLE.formatted("w"));
        List<Object> params = new ArrayList<>();
        if (projectId != null) {
            sql.append(" and w.project_id = ?");
            params.add(projectId);
        }
        if ("open".equals(status)) {
            sql.append(" and r.status in ('created', 'in_progress', 'partial')");
        } else if (status != null && !status.isBlank()) {
            sql.append(" and r.status = ?");
            params.add(status);
        }
        sql.append(" order by r.number desc limit 500");
        return db.sql(sql.toString()).params(params).query(this::requestRow).list().stream().map(this::withRequestLines).toList();
    }

    public SupplyRequestView request(UUID id) {
        return db.sql(REQUEST_SELECT + " where r.id = ?").param(id).query(this::requestRow).optional().map(this::withRequestLines)
                .orElseThrow(ApiException::notFound);
    }

    @Transactional
    public SupplyRequestView createRequest(SupplyRequestCreate request) {
        WarehouseView warehouse = stock.openWarehouseForUse(request.warehouseId());
        // Задача заявки — у проєкті складу; центральний склад поповнюється надходженнями
        if (warehouse.projectId() == null) {
            throw ApiException.validation("warehouseId", "central_not_allowed");
        }
        checkLines(request.lines().stream().map(l -> Map.entry(l.itemId(), l.quantity())).toList());
        if (request.assigneeId() != null && !keepers().contains(request.assigneeId())) {
            throw ApiException.validation("assigneeId", "not_found");
        }
        com.safetics.projects.ProjectDtos.ProjectView project = projects.get(warehouse.projectId());
        int number = next("supply_request");
        UUID id = db.sql("""
                        insert into supply_request (company_id, number, warehouse_id, needed_by, comment, created_by)
                        values (?, ?, ?, ?, ?, ?) returning id
                        """)
                .params(TenantContext.requireCompanyId(), number, warehouse.id(), request.neededBy(), blank(request.comment()), userId())
                .query(UUID.class).single();
        for (int i = 0; i < request.lines().size(); i++) {
            SupplyLine line = request.lines().get(i);
            db.sql("insert into supply_request_line (company_id, request_id, item_id, quantity, sort_order) values (?, ?, ?, ?, ?)")
                    .params(TenantContext.requireCompanyId(), id, line.itemId(), line.quantity(), i).update();
        }
        SupplyRequestView created = request(id);
        UUID assignee = request.assigneeId() != null ? request.assigneeId() : tasks.defaultSupplyAssignee(project);
        StringBuilder description = new StringBuilder();
        for (SupplyLineView line : created.lines()) {
            description.append("• ").append(name(line.itemName(), "uk")).append(" — ")
                    .append(line.quantity().stripTrailingZeros().toPlainString()).append(' ').append(line.unit()).append('\n');
        }
        if (request.neededBy() != null) {
            description.append("Потрібно до: ").append(request.neededBy().format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")))
                    .append('\n');
        }
        if (blank(request.comment()) != null) {
            description.append(request.comment().trim());
        }
        String title = "Заявка №" + number + " на склад «" + warehouse.name() + "» (позицій: " + created.lines().size() + ")";
        UUID task = tasks.createSupplyTask(project, title, description.toString().trim(), assignee, request.neededBy());
        db.sql("update supply_request set assignee_id = ?, task_id = ? where id = ?").params(assignee, task, id).update();
        audit.record("supply_request", id, "create", Map.of("number", number, "warehouse", warehouse.name()));
        return request(id);
    }

    /** Відповідальні за заявки: активні користувачі з warehouse.request; preferred — за замовчуванням для складу. */
    public List<WarehouseDtos.SupplyAssigneeView> assignees(UUID warehouseId) {
        UUID preferred = null;
        if (warehouseId != null) {
            UUID projectId = db.sql("select project_id from warehouse where id = ?").param(warehouseId).query(UUID.class)
                    .optional().orElse(null);
            if (projectId != null) {
                preferred = tasks.defaultSupplyAssignee(projects.get(projectId));
            }
        }
        UUID best = preferred;
        return db.sql("""
                        select distinct u.id, u.full_name
                        from membership m
                                 join app_user u on u.id = m.user_id
                        where m.company_id = ? and m.status = 'active' and user_can_login(m.user_id)
                          and member_has_permission(m.company_id, m.user_id, 'warehouse.request')
                        order by u.full_name
                        """)
                .param(TenantContext.requireCompanyId())
                .query((rs, n) -> new WarehouseDtos.SupplyAssigneeView(rs.getObject("id", UUID.class), rs.getString("full_name"),
                        rs.getObject("id", UUID.class).equals(best)))
                .list();
    }

    private List<UUID> keepers() {
        return assignees(null).stream().map(WarehouseDtos.SupplyAssigneeView::id).toList();
    }

    /**
     * Статус заявки → задача: створено — «Нова», в роботі / частково — «В роботі», виконано — «Виконано»,
     * скасовано — «Скасовано». Задача → заявка — у TaskWorkflow.
     */
    @Transactional
    public void syncRequestTask(UUID requestId) {
        record Link(String status, UUID taskId) {
        }
        Link link = db.sql("select status, task_id from supply_request where id = ?").param(requestId)
                .query((rs, n) -> new Link(rs.getString("status"), rs.getObject("task_id", UUID.class))).optional().orElse(null);
        if (link == null || link.taskId() == null) {
            return;
        }
        String category = switch (link.status()) {
            case "in_progress", "partial" -> "active";
            case "done" -> "done";
            case "cancelled" -> "cancelled";
            default -> null;
        };
        if (category != null) {
            tasks.moveToStatus(link.taskId(), "", category, false);
        }
    }

    @Transactional
    public SupplyRequestView setRequestStatus(UUID id, String status) {
        SupplyRequestView existing = request(id);
        boolean allowed = switch (status) {
            case "in_progress" -> "created".equals(existing.status());
            case "cancelled" -> !"done".equals(existing.status()) && !"cancelled".equals(existing.status());
            default -> false;
        };
        if (!allowed) {
            throw ApiException.conflict("request_status");
        }
        db.sql("update supply_request set status = ?, updated_at = now() where id = ?").params(status, id).update();
        audit.record("supply_request", id, status, Map.of("number", existing.number()));
        syncRequestTask(id);
        return request(id);
    }

    // ---------------------------------------------------------------- допоміжне

    private void openRequest(UUID requestId) {
        String status = db.sql("select status from supply_request where id = ?").param(requestId).query(String.class).optional()
                .orElseThrow(() -> ApiException.validation("requestId", "not_found"));
        if ("done".equals(status) || "cancelled".equals(status)) {
            throw ApiException.conflict("request_closed");
        }
    }

    private void checkLines(List<Map.Entry<UUID, BigDecimal>> lines) {
        Map<String, String> errors = new LinkedHashMap<>();
        for (int i = 0; i < lines.size(); i++) {
            if (!stock.itemExistsForUse(lines.get(i).getKey())) {
                errors.put("lines[" + i + "].itemId", "not_found");
            }
            if (lines.get(i).getValue().signum() <= 0) {
                errors.put("lines[" + i + "].quantity", "too_small");
            }
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
    }

    private int next(String table) {
        return db.sql("select coalesce(max(number), 0) + 1 from " + table).query(Integer.class).single();
    }

    private static UUID userId() {
        return TenantContext.current().map(TenantContext.Tenant::userId).orElse(null);
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String name(Map<String, String> names, String lang) {
        String value = names.get(lang);
        return value != null && !value.isBlank() ? value
                : names.values().stream().filter(v -> v != null && !v.isBlank()).findFirst().orElse("");
    }

    private static final String TRANSFER_SELECT = """
            select t.id, t.number, t.from_warehouse_id, fw.name as from_name, fw.central as from_central,
                   t.to_warehouse_id, tw.name as to_name, tw.central as to_central, t.status, t.sent_on, t.expected_on,
                   t.received_on, t.comment, t.request_id, r.number as request_number, t.discrepancy_task_id,
                   dt.number as discrepancy_task_number, cu.full_name as created_by_name, ru.full_name as received_by_name,
                   t.owner_customer_id, oc.name as owner_name
            from stock_transfer t
                     join warehouse fw on fw.id = t.from_warehouse_id
                     join warehouse tw on tw.id = t.to_warehouse_id
                     left join supply_request r on r.id = t.request_id
                     left join task dt on dt.id = t.discrepancy_task_id
                     left join app_user cu on cu.id = t.created_by
                     left join app_user ru on ru.id = t.received_by
                     left join customer oc on oc.id = t.owner_customer_id
            """;

    private static final String REQUEST_SELECT = """
            select r.id, r.number, r.warehouse_id, w.name as warehouse_name, w.central, p.code as project_code, r.needed_by,
                   r.status, r.comment, u.full_name as created_by_name, r.created_at, r.assignee_id,
                   au.full_name as assignee_name, r.task_id, tk.number as task_number
            from supply_request r
                     join warehouse w on w.id = r.warehouse_id
                     left join project p on p.id = w.project_id
                     left join app_user u on u.id = r.created_by
                     left join app_user au on au.id = r.assignee_id
                     left join task tk on tk.id = r.task_id
            """;

    private TransferView transferRow(ResultSet rs, int n) throws SQLException {
        return new TransferView(rs.getObject("id", UUID.class), rs.getInt("number"), rs.getObject("from_warehouse_id", UUID.class),
                rs.getBoolean("from_central") ? "Центральний склад" : rs.getString("from_name"),
                rs.getObject("to_warehouse_id", UUID.class),
                rs.getBoolean("to_central") ? "Центральний склад" : rs.getString("to_name"), rs.getString("status"),
                rs.getObject("sent_on", LocalDate.class), rs.getObject("expected_on", LocalDate.class),
                rs.getObject("received_on", LocalDate.class), rs.getString("comment"), rs.getObject("request_id", UUID.class),
                rs.getObject("request_number", Integer.class), rs.getObject("discrepancy_task_id", UUID.class),
                rs.getObject("discrepancy_task_number") == null ? null : rs.getLong("discrepancy_task_number"),
                rs.getString("created_by_name"), rs.getString("received_by_name"), List.of(),
                rs.getObject("owner_customer_id", UUID.class), rs.getString("owner_name"));
    }

    private TransferView withLines(TransferView t) {
        List<TransferLineView> lines = db.sql("""
                        select l.item_id, i.code, i.name, i.unit, l.quantity, l.received, l.reason
                        from stock_transfer_line l join consumable_item i on i.id = l.item_id
                        where l.transfer_id = ? order by l.sort_order
                        """)
                .param(t.id())
                .query((rs, n) -> new TransferLineView(rs.getObject("item_id", UUID.class), rs.getString("code"),
                        json.readValue(rs.getString("name"), NAMES), rs.getString("unit"), rs.getBigDecimal("quantity"),
                        rs.getBigDecimal("received"), rs.getString("reason"),
                        serials.transferRefs(t.id(), rs.getObject("item_id", UUID.class))))
                .list();
        return new TransferView(t.id(), t.number(), t.fromWarehouseId(), t.fromWarehouseName(), t.toWarehouseId(),
                t.toWarehouseName(), t.status(), t.sentOn(), t.expectedOn(), t.receivedOn(), t.comment(), t.requestId(),
                t.requestNumber(), t.discrepancyTaskId(), t.discrepancyTaskNumber(), t.createdByName(), t.receivedByName(), lines,
                t.ownerCustomerId(), t.ownerName());
    }

    private SupplyRequestView requestRow(ResultSet rs, int n) throws SQLException {
        return new SupplyRequestView(rs.getObject("id", UUID.class), rs.getInt("number"), rs.getObject("warehouse_id", UUID.class),
                rs.getBoolean("central") ? "Центральний склад" : rs.getString("warehouse_name"), rs.getString("project_code"),
                rs.getObject("needed_by", LocalDate.class), rs.getString("status"), rs.getString("comment"),
                rs.getString("created_by_name"), rs.getObject("created_at", OffsetDateTime.class), List.of(),
                rs.getObject("assignee_id", UUID.class), rs.getString("assignee_name"), rs.getObject("task_id", UUID.class),
                rs.getObject("task_number") == null ? null : rs.getLong("task_number"));
    }

    private SupplyRequestView withRequestLines(SupplyRequestView r) {
        List<SupplyLineView> lines = db.sql("""
                        select l.item_id, i.code, i.name, i.unit, l.quantity, l.received
                        from supply_request_line l join consumable_item i on i.id = l.item_id
                        where l.request_id = ? order by l.sort_order
                        """)
                .param(r.id())
                .query((rs, n) -> new SupplyLineView(rs.getObject("item_id", UUID.class), rs.getString("code"),
                        json.readValue(rs.getString("name"), NAMES), rs.getString("unit"), rs.getBigDecimal("quantity"),
                        rs.getBigDecimal("received")))
                .list();
        return new SupplyRequestView(r.id(), r.number(), r.warehouseId(), r.warehouseName(), r.projectCode(), r.neededBy(),
                r.status(), r.comment(), r.createdByName(), r.createdAt(), lines, r.assigneeId(), r.assigneeName(), r.taskId(),
                r.taskNumber());
    }
}
