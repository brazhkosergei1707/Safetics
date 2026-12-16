package com.safetics.services;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.safetics.assets.FieldDefinition;
import com.safetics.core.export.ImportDtos.ImportResult;
import com.safetics.core.export.ImportDtos.ImportRow;
import com.safetics.core.export.TableExport;
import com.safetics.core.export.TableImport;
import com.safetics.core.web.ApiException;
import com.safetics.projects.ProjectDtos.ProjectView;
import com.safetics.projects.ProjectService;
import com.safetics.services.ServiceDtos.ServiceCreateRequest;
import com.safetics.services.ServiceDtos.ServiceTypeView;

/**
 * Імпорт послуг з Excel / CSV: шаблон на проєкт × тип послуги (назва, замовник — для проєкту без замовника,
 * дати, обсяг за договором, відповідальний і робоча одиниця — списки, поля типу). Кожен рядок створюється тим
 * самим ServiceWorkflow.create (номер, головна задача, смуга в календарі) у власній точці збереження: рядок з
 * помилкою не заважає іншим. dryRun — усе відкочується, лишається звіт.
 */
@Service
public class ServiceImportService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final List<String> YES = List.of("так", "yes", "true", "1", "да", "sim");
    private static final List<String> NO = List.of("ні", "no", "false", "0", "нет", "não", "nao");

    private final JdbcClient db;
    private final ProjectService projects;
    private final ServiceTypeService types;
    private final ServiceWorkflow services;
    private final TransactionTemplate outer;
    private final TransactionTemplate nested;

    public ServiceImportService(JdbcClient db, ProjectService projects, ServiceTypeService types, ServiceWorkflow services,
                                PlatformTransactionManager transactions) {
        this.db = db;
        this.projects = projects;
        this.types = types;
        this.services = services;
        this.outer = new TransactionTemplate(transactions);
        this.nested = new TransactionTemplate(transactions);
        this.nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    /** Колонка шаблону: key — ключ помилки (name, customer, attributes.depth…), header — заголовок. */
    private record Column(String key, String header, FieldDefinition field) {
    }

    private record Context(ProjectView project, ServiceTypeView type, boolean assign, List<Column> columns,
                           Map<String, UUID> customers, Map<String, UUID> assignees, Map<String, UUID> units) {
    }

    public TableExport.File template(UUID projectId, UUID typeId, String lang) {
        Context ctx = context(projectId, typeId, lang);
        List<String> header = ctx.columns().stream().map(Column::header).toList();
        List<TableExport.Validation> lists = new ArrayList<>();
        for (int i = 0; i < ctx.columns().size(); i++) {
            Column column = ctx.columns().get(i);
            List<String> values = switch (column.key()) {
                case "customer" -> List.copyOf(ctx.customers().keySet());
                case "assignee" -> List.copyOf(ctx.assignees().keySet());
                case "unit" -> List.copyOf(ctx.units().keySet());
                default -> column.field() == null ? List.of()
                        : "enum".equals(column.field().type()) && column.field().options() != null ? column.field().options()
                        : "boolean".equals(column.field().type()) ? ("en".equals(lang) ? List.of("yes", "no") : List.of("так", "ні"))
                        : List.of();
            };
            lists.add(new TableExport.Validation(i, values));
        }
        String typeName = localized(ctx.type().name(), lang);
        String name = "safetics-services-" + ctx.project().code() + "-" + ctx.type().code();
        return new TableExport.File(name + ".xlsx", TableExport.XLSX,
                TableExport.xlsx(new TableExport.Table(header, List.of()), typeName, lists));
    }

    public ImportResult importServices(UUID projectId, UUID typeId, TableImport.Sheet sheet, String lang, boolean dryRun) {
        Context ctx = context(projectId, typeId, lang);
        Map<String, Integer> index = new HashMap<>();
        for (Column column : ctx.columns()) {
            index.put(column.key(), sheet.column(column.header()));
        }
        if (index.get("name") < 0) {
            throw ApiException.validation("file", "missing_columns");
        }
        return outer.execute(status -> {
            List<ImportRow> rows = new ArrayList<>();
            int created = 0;
            int failed = 0;
            for (int i = 0; i < sheet.rows().size(); i++) {
                List<String> row = sheet.rows().get(i);
                int rowNumber = i + 2;
                Map<String, String> errors = new LinkedHashMap<>();
                String[] detail = {null};
                String name = cell(row, index, "name");
                UUID customer = pick(ctx.customers(), cell(row, index, "customer"), "customer", errors, detail);
                LocalDate start = date(cell(row, index, "plannedStart"), "plannedStart", errors);
                LocalDate end = date(cell(row, index, "plannedEnd"), "plannedEnd", errors);
                BigDecimal contract = number(cell(row, index, "contractQuantity"), "contractQuantity", errors);
                UUID assignee = pick(ctx.assignees(), cell(row, index, "assignee"), "assignee", errors, detail);
                UUID unit = pick(ctx.units(), cell(row, index, "unit"), "unit", errors, detail);
                Map<String, Object> attributes = new LinkedHashMap<>();
                for (Column column : ctx.columns()) {
                    if (column.field() != null) {
                        Object value = attribute(column.field(), cell(row, index, column.key()), lang, column.key(), errors);
                        if (value != null) {
                            attributes.put(column.field().key(), value);
                        }
                    }
                }
                if (errors.isEmpty()) {
                    ServiceCreateRequest request = new ServiceCreateRequest(typeId, null, name.isEmpty() ? null : name, customer, null,
                            attributes, start, end, assignee, contract, unit);
                    try {
                        String code = nested.execute(s -> services.create(projectId, request).code());
                        created++;
                        rows.add(new ImportRow(rowNumber, name.isEmpty() ? code : name + " · " + code, "create", Map.of(), null));
                        continue;
                    } catch (ApiException e) {
                        if (e.fields().isEmpty()) {
                            errors.put("row", e.code());
                        } else {
                            e.fields().forEach((field, code) -> errors.put(columnKey(field), code));
                        }
                    }
                }
                failed++;
                rows.add(new ImportRow(rowNumber, name, "error", errors, detail[0]));
            }
            if (dryRun) {
                status.setRollbackOnly();
            }
            return new ImportResult(rows, created, 0, 0, failed, !dryRun);
        });
    }

    // ---------------------------------------------------------------- шаблон: колонки й списки

    private Context context(UUID projectId, UUID typeId, String lang) {
        ProjectView project = projects.get(projectId);
        if ("closed".equals(project.status())) {
            throw ApiException.conflict("project_closed");
        }
        boolean[] rights = services.importRights(project);
        if (!rights[0]) {
            throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "forbidden", Map.of());
        }
        ServiceTypeView type = types.find(typeId).orElseThrow(() -> ApiException.validation("typeId", "not_found"));
        if (type.archived()) {
            throw ApiException.validation("typeId", "archived");
        }
        boolean uk = !"en".equals(lang);
        boolean assign = rights[1];
        List<Column> columns = new ArrayList<>();
        columns.add(new Column("name", uk ? "Назва" : "Name", null));
        if (project.customerId() == null) {
            columns.add(new Column("customer", uk ? "Замовник" : "Customer", null));
        }
        columns.add(new Column("plannedStart", uk ? "План: початок" : "Planned start", null));
        columns.add(new Column("plannedEnd", uk ? "План: завершення" : "Planned end", null));
        if (type.unit() != null) {
            columns.add(new Column("contractQuantity", uk ? "Обсяг за договором" : "Contract quantity", null));
        }
        if (assign) {
            columns.add(new Column("assignee", uk ? "Відповідальний" : "Responsible", null));
            columns.add(new Column("unit", uk ? "Робоча одиниця" : "Work unit", null));
        }
        List<String> taken = new ArrayList<>(columns.stream().map(c -> c.header().toLowerCase(Locale.ROOT)).toList());
        for (FieldDefinition field : type.fields()) {
            if (FieldDefinition.LOOKUP.equals(field.type())) {
                continue;
            }
            String header = localized(field.label(), lang);
            if (header.isBlank() || taken.contains(header.toLowerCase(Locale.ROOT))) {
                header = header + " (" + field.key() + ")";
            }
            taken.add(header.toLowerCase(Locale.ROOT));
            columns.add(new Column("attributes." + field.key(), header, field));
        }
        Map<String, UUID> customers = new LinkedHashMap<>();
        if (project.customerId() == null) {
            for (ServiceDtos.CustomerOption option : services.customerOptions(projectId, null)) {
                customers.putIfAbsent(option.name(), option.id());
            }
        }
        Map<String, UUID> assignees = assign ? assignees(projectId) : Map.of();
        Map<String, UUID> units = assign ? units(projectId, typeId) : Map.of();
        return new Context(project, type, assign, columns, customers, assignees, units);
    }

    /** Хто може бути відповідальним (як перевірка виконавця задачі): ім'я; однакові імена — з телефоном. */
    private Map<String, UUID> assignees(UUID projectId) {
        record Person(UUID id, String name, String phone) {
        }
        List<Person> people = db.sql("""
                        select u.id, u.full_name, u.phone
                        from membership m
                                 join role r on r.id = m.role_id
                                 join app_user u on u.id = m.user_id
                        where m.company_id = app_company_id()
                          and m.status = 'active'
                          and r.base_code not in ('client_rep', 'client_manager')
                          and (exists (select 1 from role_permission rp
                                       where rp.role_id = m.role_id and rp.permission_code = 'project.access_all')
                               or exists (select 1 from project_access pa where pa.project_id = ? and pa.user_id = m.user_id))
                        order by u.full_name
                        """)
                .param(projectId)
                .query((rs, n) -> new Person(rs.getObject("id", UUID.class), rs.getString("full_name"), rs.getString("phone")))
                .list();
        Map<String, Long> counts = new HashMap<>();
        people.forEach(p -> counts.merge(p.name(), 1L, Long::sum));
        Map<String, UUID> result = new LinkedHashMap<>();
        for (Person p : people) {
            result.putIfAbsent(counts.get(p.name()) > 1 ? p.name() + " (" + p.phone() + ")" : p.name(), p.id());
        }
        return result;
    }

    /** Робочі одиниці проєкту, тип яких виконує тип послуги: код. */
    private Map<String, UUID> units(UUID projectId, UUID typeId) {
        Map<String, UUID> result = new LinkedHashMap<>();
        db.sql("""
                        select distinct a.code, a.id
                        from equipment_assignment ea
                                 join asset a on a.id = ea.asset_id
                                 join asset_type_service ats on ats.asset_type_id = a.asset_type_id and ats.service_type_id = ?
                        where ea.project_id = ? and ea.exclusive
                        order by a.code
                        """)
                .params(typeId, projectId)
                .query((rs, n) -> Map.entry(rs.getString("code"), rs.getObject("id", UUID.class)))
                .list().forEach(e -> result.putIfAbsent(e.getKey(), e.getValue()));
        return result;
    }

    // ---------------------------------------------------------------- значення клітинок

    private static String cell(List<String> row, Map<String, Integer> index, String key) {
        Integer column = index.get(key);
        return column == null ? "" : TableImport.Sheet.cell(row, column);
    }

    /** Значення зі списку (без регістру); порожнє — null. */
    private static UUID pick(Map<String, UUID> options, String value, String key, Map<String, String> errors, String[] detail) {
        if (value.isEmpty()) {
            return null;
        }
        for (Map.Entry<String, UUID> option : options.entrySet()) {
            if (option.getKey().equalsIgnoreCase(value)) {
                return option.getValue();
            }
        }
        errors.put(key, "invalid_option");
        detail[0] = value;
        return null;
    }

    /** ДД.ММ.РРРР, РРРР-ММ-ДД або дата Excel (число днів від 30.12.1899). */
    static LocalDate date(String value, String key, Map<String, String> errors) {
        if (value.isEmpty()) {
            return null;
        }
        try {
            if (value.matches("\\d+(\\.0+)?")) {
                return LocalDate.of(1899, 12, 30).plusDays(Long.parseLong(value.replaceAll("\\.0+$", "")));
            }
            if (value.matches("\\d{4}-\\d{2}-\\d{2}.*")) {
                return LocalDate.parse(value.substring(0, 10));
            }
            return LocalDate.parse(value, DAY);
        } catch (DateTimeParseException | NumberFormatException e) {
            errors.put(key, "invalid_date");
            return null;
        }
    }

    private static BigDecimal number(String value, String key, Map<String, String> errors) {
        if (value.isEmpty()) {
            return null;
        }
        try {
            return new BigDecimal(value.replace(" ", "").replace(" ", "").replace(',', '.'));
        } catch (NumberFormatException e) {
            errors.put(key, "invalid_number");
            return null;
        }
    }

    /** Значення поля типу у формі, яку чекає AttributeValidator; помилки обов'язковості й меж — від нього. */
    private static Object attribute(FieldDefinition field, String value, String lang, String key, Map<String, String> errors) {
        if (value.isEmpty()) {
            return null;
        }
        return switch (field.type()) {
            case "number", "integer" -> number(value, key, errors);
            case "boolean" -> {
                String v = value.toLowerCase(Locale.ROOT);
                if (YES.contains(v)) {
                    yield Boolean.TRUE;
                }
                if (NO.contains(v)) {
                    yield Boolean.FALSE;
                }
                errors.put(key, "invalid_option");
                yield null;
            }
            case "date" -> {
                LocalDate day = date(value, key, errors);
                yield day == null ? null : day.toString();
            }
            case "enum" -> {
                for (String option : field.options() == null ? List.<String>of() : field.options()) {
                    if (option.equalsIgnoreCase(value)) {
                        yield option;
                    }
                }
                errors.put(key, "invalid_option");
                yield null;
            }
            default -> value;
        };
    }

    /** Поле помилки ServiceWorkflow → колонка шаблону. */
    private static String columnKey(String field) {
        return switch (field) {
            case "customerId", "newCustomerName" -> "customer";
            case "assigneeId" -> "assignee";
            case "assetId" -> "unit";
            default -> field;
        };
    }

    private static String localized(Map<String, String> name, String lang) {
        String value = name.get(lang);
        if (value != null && !value.isBlank()) {
            return value;
        }
        return name.values().stream().filter(v -> v != null && !v.isBlank()).findFirst().orElse("");
    }
}
