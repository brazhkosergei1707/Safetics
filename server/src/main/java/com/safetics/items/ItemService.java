package com.safetics.items;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.safetics.assets.AttributeValidator;
import com.safetics.assets.StatusDefinition;
import com.safetics.core.audit.AuditService;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;
import com.safetics.items.ItemDtos.ItemCreateRequest;
import com.safetics.items.ItemDtos.ItemDetail;
import com.safetics.items.ItemDtos.ItemHistoryView;
import com.safetics.items.ItemDtos.ItemPage;
import com.safetics.items.ItemDtos.ItemReportLink;
import com.safetics.items.ItemDtos.ItemTypeView;
import com.safetics.items.ItemDtos.ItemUpdateRequest;
import com.safetics.items.ItemDtos.ItemView;
import com.safetics.items.ItemDtos.ReportItemRequest;
import com.safetics.items.ItemDtos.ReportItemView;
import com.safetics.monthly.MonthCloses;
import com.safetics.projects.ProjectDtos.ProjectView;
import com.safetics.projects.ProjectRoles;
import com.safetics.projects.ProjectService;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Елементи: окрема сутність з історією (лише додавання). Створюються з рапорту (відповідальний виконавець,
 * супервайзер, менеджер — як рапорт), із задачі або з картки послуги (менеджер і супервайзер проєкту);
 * змінюються з пізніших рапортів, задач і картки. Дані створення (тип, номер, послуга, хто знайшов, час,
 * координати) блокуються, коли рапорт-джерело перевірено або місяць закрито; статус і поля — ні.
 */
@Service
public class ItemService {

    private static final TypeReference<Map<String, String>> NAME = new TypeReference<>() {
    };
    private static final TypeReference<Map<String, Object>> VALUES = new TypeReference<>() {
    };

    static final String SELECT = """
            select i.id, i.type_id, t.code as type_code, t.name as type_name, i.number, i.status, i.project_id,
                   p.code as project_code, i.service_id, s.code as service_code, i.attributes, i.latitude, i.longitude,
                   i.found_at, i.found_by, pe.full_name as found_by_name, i.asset_id, a.code as asset_code, i.source,
                   i.shift_id, ws.shift_date, i.report_id, r.status as report_status, i.task_id, tk.number as task_number,
                   i.version, i.created_at, p.status as project_status
            from item i
                     join item_type t on t.id = i.type_id
                     join project p on p.id = i.project_id
                     left join service s on s.id = i.service_id
                     left join personnel pe on pe.id = i.found_by
                     left join asset a on a.id = i.asset_id
                     left join work_shift ws on ws.id = i.shift_id
                     left join shift_report r on r.id = i.report_id
                     left join task tk on tk.id = i.task_id
            """;

    /** Фільтр списку й експорту; field + value — значення поля типу (attributes ->> field). */
    public record ItemFilter(UUID typeId, UUID projectId, UUID serviceId, UUID taskId, String status, LocalDate from,
                             LocalDate to, String field, String value, String query, int limit, int offset) {
    }

    /** Рядок журналу рапорту: задача (послуга нового елемента) і початок (час знахідки). */
    public record ReportRow(UUID taskId, int startMinute) {
    }

    /** Рапорт, у якому створюються й змінюються елементи. */
    public record ReportContext(UUID projectId, UUID shiftId, OffsetDateTime startsAt, UUID assetId, UUID reportId) {
    }

    /** Зміна елемента в рапорті — для обсягу коду «з реєстру елементів». */
    public record ReportLink(Integer timeIndex, UUID typeId, String action, String statusTo) {
    }

    private record Link(UUID itemId, String action, String statusFrom, String statusTo) {
    }

    private record Stored(UUID id, UUID typeId, UUID projectId, UUID serviceId, String status,
                          Map<String, Object> attributes, BigDecimal latitude, BigDecimal longitude, UUID foundBy,
                          UUID reportId, String source, int version) {
    }

    private final JdbcClient db;
    private final JsonMapper json;
    private final ItemTypeService types;
    private final LookupService lookups;
    private final ProjectService projects;
    private final ProjectRoles roles;
    private final MonthCloses months;
    private final AuditService audit;

    public ItemService(JdbcClient db, JsonMapper json, ItemTypeService types, LookupService lookups,
                       ProjectService projects, ProjectRoles roles, MonthCloses months, AuditService audit) {
        this.db = db;
        this.json = json;
        this.types = types;
        this.lookups = lookups;
        this.projects = projects;
        this.roles = roles;
        this.months = months;
        this.audit = audit;
    }

    // ---------------------------------------------------------------- читання

    @Transactional(readOnly = true)
    public ItemPage list(ItemFilter filter) {
        StringBuilder where = new StringBuilder(" where true");
        List<Object> params = new ArrayList<>();
        where(filter, where, params);
        long total = db.sql("select count(*) from item i" + where).params(params).query(Long.class).single();
        List<Object> page = new ArrayList<>(params);
        page.add(Math.max(1, Math.min(filter.limit(), 1000)));
        page.add(Math.max(0, filter.offset()));
        Map<UUID, Boolean> rights = new HashMap<>();
        List<ItemView> items = db.sql(SELECT + where + " order by i.found_at desc, i.number desc limit ? offset ?")
                .params(page).query((rs, n) -> map(rs, rights)).list();
        return new ItemPage(items, total);
    }

    /** Усі елементи за фільтром (експорт, до 10 000). */
    @Transactional(readOnly = true)
    public List<ItemView> all(ItemFilter filter) {
        StringBuilder where = new StringBuilder(" where true");
        List<Object> params = new ArrayList<>();
        where(filter, where, params);
        Map<UUID, Boolean> rights = new HashMap<>();
        return db.sql(SELECT + where + " order by p.code, i.found_at, i.number limit 10000")
                .params(params).query((rs, n) -> map(rs, rights)).list();
    }

    @Transactional(readOnly = true)
    public ItemView get(UUID id) {
        return find(id).orElseThrow(ApiException::notFound);
    }

    private Optional<ItemView> find(UUID id) {
        Map<UUID, Boolean> rights = new HashMap<>();
        return db.sql(SELECT + " where i.id = ?").param(id).query((rs, n) -> map(rs, rights)).optional();
    }

    @Transactional(readOnly = true)
    public ItemDetail detail(UUID id) {
        ItemView item = get(id);
        List<ItemHistoryView> history = db.sql("""
                        select h.action, h.changes, h.report_id, r.shift_id, ws.shift_date, a.code as asset_code, h.task_id,
                               tk.number as task_number, u.full_name, h.created_at
                        from item_history h
                                 left join shift_report r on r.id = h.report_id
                                 left join work_shift ws on ws.id = r.shift_id
                                 left join asset a on a.id = ws.asset_id
                                 left join task tk on tk.id = h.task_id
                                 left join app_user u on u.id = h.author_id
                        where h.item_id = ?
                        order by h.created_at, h.id
                        """)
                .param(id)
                .query((rs, n) -> new ItemHistoryView(rs.getString("action"), json.readValue(rs.getString("changes"), VALUES),
                        rs.getObject("report_id", UUID.class), rs.getObject("shift_id", UUID.class),
                        rs.getObject("shift_date", LocalDate.class), rs.getString("asset_code"),
                        rs.getObject("task_id", UUID.class), rs.getObject("task_number") == null ? null : rs.getLong("task_number"),
                        rs.getString("full_name"), rs.getObject("created_at", OffsetDateTime.class)))
                .list();
        List<ItemReportLink> reports = db.sql("""
                        select ws.id, ws.shift_date, a.code, ws.shift_name, ri.action, ri.status_to
                        from shift_report_item ri
                                 join shift_report r on r.id = ri.report_id
                                 join work_shift ws on ws.id = r.shift_id
                                 join asset a on a.id = ws.asset_id
                        where ri.item_id = ?
                        order by ws.starts_at
                        """)
                .param(id)
                .query((rs, n) -> new ItemReportLink(rs.getObject("id", UUID.class), rs.getObject("shift_date", LocalDate.class),
                        rs.getString("code"), rs.getString("shift_name"), rs.getString("action"), rs.getString("status_to")))
                .list();
        return new ItemDetail(item, history, reports);
    }

    // ---------------------------------------------------------------- із задачі, послуги, картки

    @Transactional
    public ItemView createForTask(UUID taskId, ItemCreateRequest request) {
        Object[] task = db.sql("select project_id, service_id, asset_id from task where id = ?").param(taskId)
                .query((rs, n) -> new Object[] {rs.getObject("project_id", UUID.class), rs.getObject("service_id", UUID.class),
                        rs.getObject("asset_id", UUID.class)})
                .optional().orElseThrow(ApiException::notFound);
        UUID projectId = (UUID) task[0];
        requireEditor(projectId);
        UUID serviceId = request.serviceId() != null ? request.serviceId() : (UUID) task[1];
        return get(createManual(projectId, serviceId, (UUID) task[2], "task", taskId, request));
    }

    @Transactional
    public ItemView createForService(UUID serviceId, ItemCreateRequest request) {
        UUID projectId = db.sql("select project_id from service where id = ?").param(serviceId).query(UUID.class)
                .optional().orElseThrow(ApiException::notFound);
        requireEditor(projectId);
        return get(createManual(projectId, serviceId, null, "service", null, request));
    }

    private UUID createManual(UUID projectId, UUID serviceId, UUID assetId, String source, UUID taskId,
                              ItemCreateRequest request) {
        ItemTypeView type = types.find(request.typeId()).orElseThrow(() -> ApiException.validation("typeId", "not_found"));
        if (type.archived()) {
            throw ApiException.validation("typeId", "archived");
        }
        Map<String, String> errors = new LinkedHashMap<>();
        if (serviceId != null && !serviceInProject(serviceId, projectId)) {
            errors.put("serviceId", "not_found");
        }
        String status = request.status() == null || request.status().isBlank() ? type.statuses().getFirst().code()
                : request.status();
        checkStatus(type, status, "status", errors);
        Map<String, Object> attributes = attributes(type, request.attributes(), Map.of(), "attributes.", errors);
        checkCoordinates(type, request.latitude(), request.longitude(), "", errors);
        if (request.foundById() != null && !exists("select 1 from personnel where id = ?", request.foundById())) {
            errors.put("foundById", "not_found");
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        OffsetDateTime foundAt = request.foundAt() != null ? request.foundAt() : OffsetDateTime.now();
        UUID id = insert(projectId, serviceId, type, status, attributes, request.latitude(), request.longitude(), foundAt,
                request.foundById(), assetId, source, null, null, taskId);
        audit.record("item", id, "create", Map.of("source", source, "type", type.code()));
        return id;
    }

    /** Зміна з картки або задачі: менеджер і супервайзер проєкту. */
    @Transactional
    public ItemView update(UUID id, ItemUpdateRequest request) {
        Stored item = stored(id).orElseThrow(ApiException::notFound);
        requireEditor(item.projectId());
        if (item.version() != request.version()) {
            throw ApiException.conflict("stale_version");
        }
        ItemTypeView type = types.get(item.typeId());
        Map<String, String> errors = new LinkedHashMap<>();
        String status = request.status() == null || request.status().isBlank() ? item.status() : request.status();
        checkStatus(type, status, "status", errors);
        Map<String, Object> attributes = attributes(type, request.attributes(), item.attributes(), "attributes.", errors);
        checkCoordinates(type, request.latitude(), request.longitude(), "", errors);
        if (request.taskId() != null && !exists("select 1 from task where id = ? and project_id = ?", request.taskId(),
                item.projectId())) {
            errors.put("taskId", "not_found");
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
        boolean creationChanged = !Objects.equals(request.foundById(), item.foundBy())
                || !same(request.latitude(), item.latitude()) || !same(request.longitude(), item.longitude());
        if (creationChanged && locked(id)) {
            throw ApiException.conflict("item_locked");
        }
        apply(item, status, attributes, request.foundById(), request.latitude(), request.longitude(), true, null,
                request.taskId());
        return get(id);
    }

    // ---------------------------------------------------------------- рапорт

    /** Перевірка розділу «Елементи» рапорту; помилки — items[i].поле. */
    public void validateReport(UUID projectId, UUID shiftId, UUID reportId, List<ReportItemRequest> entries,
                               List<ReportRow> rows, Map<String, String> errors) {
        Map<UUID, Link> previous = reportId == null ? Map.of() : links(reportId);
        Set<UUID> crew = new HashSet<>(asSystem(() -> db.sql("select personnel_id from work_shift_crew where shift_id = ?")
                .param(shiftId).query(UUID.class).list()));
        Set<UUID> seen = new HashSet<>();
        for (int i = 0; i < entries.size(); i++) {
            ReportItemRequest entry = entries.get(i);
            String prefix = "items[" + i + "].";
            ItemTypeView type;
            Stored item = null;
            if (entry.itemId() == null) {
                Optional<ItemTypeView> found = entry.typeId() == null ? Optional.empty() : types.find(entry.typeId());
                if (found.isEmpty()) {
                    errors.put(prefix + "typeId", entry.typeId() == null ? "required" : "not_found");
                    continue;
                }
                type = found.get();
                if (type.archived()) {
                    errors.put(prefix + "typeId", "archived");
                }
            } else {
                if (!seen.add(entry.itemId())) {
                    errors.put(prefix + "itemId", "duplicate");
                    continue;
                }
                item = stored(entry.itemId()).filter(s -> s.projectId().equals(projectId)).orElse(null);
                if (item == null) {
                    errors.put(prefix + "itemId", "not_found");
                    continue;
                }
                type = types.get(item.typeId());
            }
            boolean creation = item == null || isCreatedHere(previous, entry.itemId());
            if (entry.status() != null && !entry.status().isBlank()) {
                checkStatus(type, entry.status(), prefix + "status", errors);
            }
            attributes(type, entry.attributes(), item == null ? Map.of() : item.attributes(), prefix + "attributes.", errors);
            if (creation) {
                checkCoordinates(type, entry.latitude(), entry.longitude(), prefix, errors);
                if (entry.foundById() != null && !crew.contains(entry.foundById())) {
                    errors.put(prefix + "foundById", "not_in_crew");
                }
                if (item == null && entry.serviceId() != null && !serviceInProject(entry.serviceId(), projectId)) {
                    errors.put(prefix + "serviceId", "not_found");
                }
            }
            if (entry.timeIndex() != null && (entry.timeIndex() < 0 || entry.timeIndex() >= rows.size())) {
                errors.put(prefix + "timeIndex", "invalid_option");
            }
        }
        // Прибраний з чернетки новий елемент видаляється — лише якщо його ще ніде не змінювали
        for (Link link : previous.values()) {
            if ("create".equals(link.action()) && !seen.contains(link.itemId()) && changedElsewhere(link.itemId(), reportId)) {
                errors.put("items", "item_has_changes");
            }
        }
    }

    /** Зберегти розділ «Елементи» рапорту (після перевірки): створення, зміни, відкат прибраних. */
    public void applyReport(ReportContext context, List<ReportItemRequest> entries, List<ReportRow> rows) {
        Map<UUID, Link> previous = links(context.reportId());
        Set<UUID> kept = new HashSet<>();
        List<Object[]> newLinks = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            ReportItemRequest entry = entries.get(i);
            ReportRow row = entry.timeIndex() == null ? null : rows.get(entry.timeIndex());
            if (entry.itemId() == null) {
                ItemTypeView type = types.get(entry.typeId());
                String status = blank(entry.status()) ? type.statuses().getFirst().code() : entry.status();
                UUID serviceId = entry.serviceId() != null ? entry.serviceId()
                        : row == null || row.taskId() == null ? null
                        : asSystem(() -> db.sql("select service_id from task where id = ?").param(row.taskId())
                                .query(UUID.class).optional().orElse(null));
                OffsetDateTime foundAt = context.startsAt().plusMinutes(row == null ? 0 : row.startMinute());
                Map<String, Object> attributes = attributes(type, entry.attributes(), Map.of(), "", new HashMap<>());
                UUID id = insert(context.projectId(), serviceId, type, status, attributes, entry.latitude(),
                        entry.longitude(), foundAt, entry.foundById(), context.assetId(), "report", context.shiftId(),
                        context.reportId(), null);
                kept.add(id);
                newLinks.add(new Object[] {id, entry.timeIndex(), "create", null, status, i});
                continue;
            }
            Stored item = stored(entry.itemId()).orElseThrow();
            ItemTypeView type = types.get(item.typeId());
            String status = blank(entry.status()) ? item.status() : entry.status();
            Map<String, Object> attributes = attributes(type, entry.attributes(), item.attributes(), "", new HashMap<>());
            kept.add(item.id());
            if (isCreatedHere(previous, item.id())) {
                apply(item, status, attributes, entry.foundById(), entry.latitude(), entry.longitude(), true,
                        context.reportId(), null);
                newLinks.add(new Object[] {item.id(), entry.timeIndex(), "create", null, status, i});
            } else {
                Link link = previous.get(item.id());
                String from = link != null && "status".equals(link.action()) ? link.statusFrom() : item.status();
                apply(item, status, attributes, item.foundBy(), item.latitude(), item.longitude(), false,
                        context.reportId(), null);
                if (!status.equals(from)) {
                    newLinks.add(new Object[] {item.id(), entry.timeIndex(), "status", from, status, i});
                }
            }
        }
        for (Link link : previous.values()) {
            if (kept.contains(link.itemId())) {
                continue;
            }
            if ("create".equals(link.action())) {
                db.sql("delete from item where id = ?").param(link.itemId()).update();
                audit.record("item", link.itemId(), "delete", Map.of("reportId", context.reportId()));
            } else {
                // Прибрана зміна статусу: повернути попередній, якщо відтоді статус не змінювали
                stored(link.itemId()).filter(s -> s.status().equals(link.statusTo())).ifPresent(s -> apply(s,
                        link.statusFrom(), s.attributes(), s.foundBy(), s.latitude(), s.longitude(), false,
                        context.reportId(), null));
            }
        }
        db.sql("delete from shift_report_item where report_id = ?").param(context.reportId()).update();
        UUID companyId = TenantContext.requireCompanyId();
        for (Object[] link : newLinks) {
            db.sql("""
                            insert into shift_report_item (company_id, report_id, item_id, time_index, action, status_from,
                                                           status_to, sort_order)
                            values (?, ?, ?, ?, ?, ?, ?, ?)
                            """)
                    .params(companyId, context.reportId(), link[0], link[1], link[2], link[3], link[4], link[5]).update();
        }
    }

    /** Елементи рапорту; clientOnly — лише типи «видно замовнику» (портал). */
    public List<ReportItemView> reportItems(UUID reportId, boolean clientOnly) {
        return db.sql("""
                        select ri.item_id, i.number, i.type_id, t.name as type_name, ri.action, ri.time_index, i.service_id,
                               s.code as service_code, coalesce(ri.status_to, i.status) as status, ri.status_from,
                               i.attributes, i.found_by, pe.full_name, i.latitude, i.longitude, i.project_id,
                               r.status as report_status, ws.shift_date
                        from shift_report_item ri
                                 join item i on i.id = ri.item_id
                                 join item_type t on t.id = i.type_id
                                 left join service s on s.id = i.service_id
                                 left join personnel pe on pe.id = i.found_by
                                 left join shift_report r on r.id = i.report_id
                                 left join work_shift ws on ws.id = i.shift_id
                        where ri.report_id = ?""" + (clientOnly ? " and t.client_visible" : "") + """

                        order by ri.sort_order
                        """)
                .param(reportId)
                .query((rs, n) -> new ReportItemView(rs.getObject("item_id", UUID.class), rs.getString("number"),
                        rs.getObject("type_id", UUID.class), json.readValue(rs.getString("type_name"), NAME),
                        rs.getString("action"), rs.getObject("time_index") == null ? null : rs.getInt("time_index"),
                        rs.getObject("service_id", UUID.class), rs.getString("service_code"), rs.getString("status"),
                        rs.getString("status_from"), json.readValue(rs.getString("attributes"), VALUES),
                        rs.getObject("found_by", UUID.class), rs.getString("full_name"), rs.getBigDecimal("latitude"),
                        rs.getBigDecimal("longitude"), lockedFor(rs.getString("report_status"),
                        rs.getObject("project_id", UUID.class), rs.getObject("shift_date", LocalDate.class))))
                .list();
    }

    /** Зміни елементів рапорту з рядком журналу — для обсягу «з реєстру елементів». */
    public List<ReportLink> reportLinks(UUID reportId) {
        return db.sql("""
                        select ri.time_index, i.type_id, ri.action, ri.status_to
                        from shift_report_item ri join item i on i.id = ri.item_id
                        where ri.report_id = ?
                        """)
                .param(reportId)
                .query((rs, n) -> new ReportLink(rs.getObject("time_index") == null ? null : rs.getInt("time_index"),
                        rs.getObject("type_id", UUID.class), rs.getString("action"), rs.getString("status_to")))
                .list();
    }

    // ---------------------------------------------------------------- спільне

    private UUID insert(UUID projectId, UUID serviceId, ItemTypeView type, String status, Map<String, Object> attributes,
                        BigDecimal latitude, BigDecimal longitude, OffsetDateTime foundAt, UUID foundBy, UUID assetId,
                        String source, UUID shiftId, UUID reportId, UUID taskId) {
        UUID companyId = TenantContext.requireCompanyId();
        int seq = db.sql("""
                        insert into item_counter (company_id, scope_id, type_id, last_seq) values (?, ?, ?, 1)
                        on conflict (scope_id, type_id) do update set last_seq = item_counter.last_seq + 1
                        returning last_seq
                        """)
                .params(companyId, serviceId != null ? serviceId : projectId, type.id()).query(Integer.class).single();
        String number = type.numberPrefix() + "-" + String.format("%03d", seq);
        UUID id = db.sql("""
                        insert into item (company_id, type_id, project_id, service_id, seq, number, status, attributes,
                                          latitude, longitude, found_at, found_by, asset_id, source, shift_id, report_id,
                                          task_id, created_by)
                        values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        returning id
                        """)
                .params(companyId, type.id(), projectId, serviceId, seq, number, status, json.writeValueAsString(attributes),
                        latitude, longitude, foundAt, foundBy, assetId, source, shiftId, reportId, taskId, currentUserId())
                .query(UUID.class).single();
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("number", number);
        snapshot.put("status", status);
        attributes.forEach((key, value) -> snapshot.put("attributes." + key, value));
        if (latitude != null) {
            snapshot.put("latitude", latitude);
            snapshot.put("longitude", longitude);
        }
        history(id, "create", snapshot, reportId, taskId);
        return id;
    }

    /** Записати зміни з історією; creation — змінюються й дані створення (хто знайшов, координати). */
    private void apply(Stored item, String status, Map<String, Object> attributes, UUID foundBy, BigDecimal latitude,
                       BigDecimal longitude, boolean creation, UUID reportId, UUID taskId) {
        Map<String, Object> changes = new LinkedHashMap<>();
        Set<String> keys = new HashSet<>(item.attributes().keySet());
        keys.addAll(attributes.keySet());
        for (String key : keys) {
            Object before = item.attributes().get(key);
            Object after = attributes.get(key);
            if (!sameValue(before, after)) {
                changes.put("attributes." + key, Arrays.asList(before, after));
            }
        }
        UUID newFoundBy = creation ? foundBy : item.foundBy();
        BigDecimal newLatitude = creation ? latitude : item.latitude();
        BigDecimal newLongitude = creation ? longitude : item.longitude();
        if (!Objects.equals(newFoundBy, item.foundBy())) {
            changes.put("foundById", Arrays.asList(item.foundBy(), newFoundBy));
        }
        if (!same(newLatitude, item.latitude()) || !same(newLongitude, item.longitude())) {
            changes.put("latitude", Arrays.asList(item.latitude(), newLatitude));
            changes.put("longitude", Arrays.asList(item.longitude(), newLongitude));
        }
        boolean statusChanged = !status.equals(item.status());
        if (changes.isEmpty() && !statusChanged) {
            return;
        }
        db.sql("""
                        update item set status = ?, attributes = cast(? as jsonb), found_by = ?, latitude = ?, longitude = ?,
                                        version = version + 1, updated_at = now()
                        where id = ?
                        """)
                .params(status, json.writeValueAsString(attributes), newFoundBy, newLatitude, newLongitude, item.id()).update();
        if (statusChanged) {
            Map<String, Object> statusChange = new LinkedHashMap<>();
            statusChange.put("status", Arrays.asList(item.status(), status));
            history(item.id(), "status", statusChange, reportId, taskId);
        }
        if (!changes.isEmpty()) {
            history(item.id(), "update", changes, reportId, taskId);
        }
        audit.record("item", item.id(), statusChanged ? "status" : "update", Map.of("status", status));
    }

    private void history(UUID itemId, String action, Map<String, Object> changes, UUID reportId, UUID taskId) {
        db.sql("""
                        insert into item_history (company_id, item_id, action, changes, report_id, task_id, author_id)
                        values (?, ?, ?, cast(? as jsonb), ?, ?, ?)
                        """)
                .params(TenantContext.requireCompanyId(), itemId, action, json.writeValueAsString(changes), reportId, taskId,
                        currentUserId())
                .update();
    }

    private Map<String, Object> attributes(ItemTypeView type, Map<String, Object> input, Map<String, Object> previous,
                                           String prefix, Map<String, String> errors) {
        AttributeValidator.Result result = AttributeValidator.validate(type.fields(), input, lookups.lookups(), previous);
        result.errors().forEach((key, code) -> errors.put(prefix + key, code));
        return new LinkedHashMap<>(result.values());
    }

    private static void checkStatus(ItemTypeView type, String status, String key, Map<String, String> errors) {
        if (type.statuses().stream().map(StatusDefinition::code).noneMatch(status::equals)) {
            errors.put(key, "invalid_option");
        }
    }

    private static void checkCoordinates(ItemTypeView type, BigDecimal latitude, BigDecimal longitude, String prefix,
                                         Map<String, String> errors) {
        if (latitude == null && longitude == null) {
            if (type.requiresCoordinates()) {
                errors.put(prefix + "latitude", "required");
            }
            return;
        }
        if (latitude == null) {
            errors.put(prefix + "latitude", "required");
        } else if (latitude.abs().compareTo(BigDecimal.valueOf(90)) > 0) {
            errors.put(prefix + "latitude", "too_large");
        }
        if (longitude == null) {
            errors.put(prefix + "longitude", "required");
        } else if (longitude.abs().compareTo(BigDecimal.valueOf(180)) > 0) {
            errors.put(prefix + "longitude", "too_large");
        }
    }

    private Map<UUID, Link> links(UUID reportId) {
        Map<UUID, Link> result = new LinkedHashMap<>();
        db.sql("select item_id, action, status_from, status_to from shift_report_item where report_id = ?").param(reportId)
                .query((rs, n) -> result.put(rs.getObject("item_id", UUID.class), new Link(rs.getObject("item_id", UUID.class),
                        rs.getString("action"), rs.getString("status_from"), rs.getString("status_to"))))
                .list();
        return result;
    }

    private static boolean isCreatedHere(Map<UUID, Link> previous, UUID itemId) {
        Link link = itemId == null ? null : previous.get(itemId);
        return link != null && "create".equals(link.action());
    }

    /** Елемент змінювали поза цим рапортом (інший рапорт, задача, картка). */
    private boolean changedElsewhere(UUID itemId, UUID reportId) {
        return asSystem(() -> exists("""
                select 1 from item_history where item_id = ? and report_id is distinct from ?
                union all
                select 1 from shift_report_item where item_id = ? and report_id <> ?
                """, itemId, reportId, itemId, reportId));
    }

    private Optional<Stored> stored(UUID id) {
        return db.sql("""
                        select id, type_id, project_id, service_id, status, attributes, latitude, longitude, found_by,
                               report_id, source, version
                        from item where id = ?
                        """)
                .param(id)
                .query((rs, n) -> new Stored(rs.getObject("id", UUID.class), rs.getObject("type_id", UUID.class),
                        rs.getObject("project_id", UUID.class), rs.getObject("service_id", UUID.class), rs.getString("status"),
                        json.readValue(rs.getString("attributes"), VALUES), rs.getBigDecimal("latitude"),
                        rs.getBigDecimal("longitude"), rs.getObject("found_by", UUID.class),
                        rs.getObject("report_id", UUID.class), rs.getString("source"), rs.getInt("version")))
                .optional();
    }

    /** Дані створення заблоковані: рапорт-джерело перевірено або місяць зміни закрито. */
    private boolean locked(UUID id) {
        return db.sql("""
                        select r.status, i.project_id, ws.shift_date
                        from item i left join shift_report r on r.id = i.report_id left join work_shift ws on ws.id = i.shift_id
                        where i.id = ?
                        """)
                .param(id)
                .query((rs, n) -> lockedFor(rs.getString("status"), rs.getObject("project_id", UUID.class),
                        rs.getObject("shift_date", LocalDate.class)))
                .optional().orElse(false);
    }

    private boolean lockedFor(String reportStatus, UUID projectId, LocalDate shiftDate) {
        return "accepted".equals(reportStatus) || (shiftDate != null && months.isClosed(projectId, shiftDate));
    }

    private boolean serviceInProject(UUID serviceId, UUID projectId) {
        return exists("select 1 from service where id = ? and project_id = ?", serviceId, projectId);
    }

    /** Менеджер (project.manage) або супервайзер проєкту; проєкт відкритий. */
    private void requireEditor(UUID projectId) {
        ProjectView project = projects.get(projectId);
        if ("closed".equals(project.status())) {
            throw ApiException.conflict("project_closed");
        }
        if (!canEdit(projectId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "forbidden", Map.of());
        }
    }

    private boolean canEdit(UUID projectId) {
        return hasAuthority("project.manage") || (hasAuthority("item.view") && roles.isSupervisor(projectId));
    }

    private static void where(ItemFilter f, StringBuilder where, List<Object> params) {
        if (f.typeId() != null) {
            where.append(" and i.type_id = ?");
            params.add(f.typeId());
        }
        if (f.projectId() != null) {
            where.append(" and i.project_id = ?");
            params.add(f.projectId());
        }
        if (f.serviceId() != null) {
            where.append(" and i.service_id = ?");
            params.add(f.serviceId());
        }
        if (f.taskId() != null) {
            where.append(" and (i.task_id = ? or exists (select 1 from item_history h where h.item_id = i.id and h.task_id = ?))");
            params.add(f.taskId());
            params.add(f.taskId());
        }
        if (f.status() != null && !f.status().isBlank()) {
            where.append(" and i.status = ?");
            params.add(f.status());
        }
        // Дата знахідки — за часовим поясом проєкту
        String foundDate = "(i.found_at at time zone (select pp.time_zone from project pp where pp.id = i.project_id))::date";
        if (f.from() != null) {
            where.append(" and ").append(foundDate).append(" >= ?");
            params.add(f.from());
        }
        if (f.to() != null) {
            where.append(" and ").append(foundDate).append(" <= ?");
            params.add(f.to());
        }
        if (f.field() != null && !f.field().isBlank() && f.value() != null && !f.value().isBlank()) {
            where.append(" and i.attributes ->> ? ilike ?");
            params.add(f.field());
            params.add("%" + f.value().trim() + "%");
        }
        if (f.query() != null && !f.query().isBlank()) {
            where.append(" and i.number ilike ?");
            params.add("%" + f.query().trim() + "%");
        }
    }

    private ItemView map(ResultSet rs, Map<UUID, Boolean> rights) throws SQLException {
        UUID projectId = rs.getObject("project_id", UUID.class);
        boolean open = "active".equals(rs.getString("project_status"));
        boolean editable = open && rights.computeIfAbsent(projectId, this::canEdit);
        LocalDate shiftDate = rs.getObject("shift_date", LocalDate.class);
        return new ItemView(
                rs.getObject("id", UUID.class),
                rs.getObject("type_id", UUID.class),
                rs.getString("type_code"),
                json.readValue(rs.getString("type_name"), NAME),
                rs.getString("number"),
                rs.getString("status"),
                projectId,
                rs.getString("project_code"),
                rs.getObject("service_id", UUID.class),
                rs.getString("service_code"),
                json.readValue(rs.getString("attributes"), VALUES),
                rs.getBigDecimal("latitude"),
                rs.getBigDecimal("longitude"),
                rs.getObject("found_at", OffsetDateTime.class),
                rs.getObject("found_by", UUID.class),
                rs.getString("found_by_name"),
                rs.getObject("asset_id", UUID.class),
                rs.getString("asset_code"),
                rs.getString("source"),
                rs.getObject("shift_id", UUID.class),
                shiftDate,
                rs.getObject("report_id", UUID.class),
                rs.getObject("task_id", UUID.class),
                rs.getObject("task_number") == null ? null : rs.getLong("task_number"),
                lockedFor(rs.getString("report_status"), projectId, shiftDate),
                editable,
                rs.getInt("version"),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    private boolean exists(String sql, Object... params) {
        return Boolean.TRUE.equals(db.sql("select exists (" + sql + ")").params(params).query(Boolean.class).single());
    }

    private static boolean same(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    private static boolean sameValue(Object a, Object b) {
        if (a instanceof Number && b instanceof Number) {
            return new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString())) == 0;
        }
        return Objects.equals(a == null ? null : a.toString(), b == null ? null : b.toString());
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    static boolean hasAuthority(String code) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getAuthorities().stream().anyMatch(a -> code.equals(a.getAuthority()));
    }

    private static UUID currentUserId() {
        return TenantContext.current().map(TenantContext.Tenant::userId).orElse(null);
    }

    /** Від імені системи (app.system у межах транзакції), попереднє значення відновлюється. */
    private <T> T asSystem(Supplier<T> action) {
        String previous = db.sql("select coalesce(current_setting('app.system', true), '')").query(String.class).single();
        db.sql("select set_config('app.system', 'on', true)").query(String.class).single();
        try {
            return action.get();
        } finally {
            db.sql("select set_config('app.system', ?, true)").param(previous).query(String.class).single();
        }
    }
}
