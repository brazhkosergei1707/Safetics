package com.safetics.assets;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;

import com.safetics.assets.AssetDtos.AssetTypeRequest;
import com.safetics.assets.AssetDtos.InstallTemplateResponse;
import com.safetics.core.audit.AuditService;
import com.safetics.core.web.ApiException;
import com.safetics.items.ItemDtos.ItemTypeRequest;
import com.safetics.items.ItemDtos.LookupListRequest;
import com.safetics.items.ItemDtos.LookupValueRequest;
import com.safetics.items.ItemTypeService;
import com.safetics.items.LookupService;
import com.safetics.personnel.PersonnelDtos.PositionRequest;
import com.safetics.personnel.PositionService;
import com.safetics.reports.ActivityCodeService;
import com.safetics.reports.ConsumableItemService;
import com.safetics.reports.ReportCatalogDtos.ActivityCodeRequest;
import com.safetics.reports.ReportCatalogDtos.ConsumableItemRequest;
import com.safetics.services.ServiceDtos.ServiceTypeRequest;
import com.safetics.services.ServiceTypeService;
import com.safetics.tasks.TaskDtos.TaskTypeRequest;
import com.safetics.tasks.TaskTypeService;

import tools.jackson.databind.json.JsonMapper;

/**
 * Галузеві шаблони: JSON-файли в {@code resources/templates}. Встановлення копіює типи обладнання
 * і посади в компанію; далі компанія змінює свою копію, а повторне встановлення наявні типи не перезаписує.
 */
@Service
public class TemplateService {

    private static final Pattern KEY = Pattern.compile("^[a-z0-9-]{1,50}$");

    /** Вміст файлу шаблону. Пізніше сюди додадуться коди операцій, чек-листи. */
    public record TemplateDefinition(String key, Map<String, String> name, List<AssetTypeRequest> assetTypes,
                                     List<PositionRequest> positions, List<TemplateServiceType> serviceTypes,
                                     List<TaskTypeRequest> taskTypes, List<ActivityCodeRequest> activityCodes,
                                     List<ConsumableItemRequest> consumableItems, List<TemplateLookupList> lookupLists,
                                     List<ItemTypeRequest> itemTypes) {
    }

    /** Довідник у шаблоні: значення з вкладеними (категорія → модель). */
    public record TemplateLookupList(String code, Map<String, String> name, List<TemplateLookupValue> values) {
    }

    public record TemplateLookupValue(String code, Map<String, String> label, List<TemplateLookupValue> children) {
    }

    /** Тип послуги в шаблоні: taskType — код типу головної задачі з цього ж шаблону (порожній — «Виконати …»). */
    public record TemplateServiceType(String code, Map<String, String> name, List<FieldDefinition> fields,
                                      String taskType, String unit) {
    }

    private final JsonMapper json;
    private final AssetTypeService types;
    private final PositionService positions;
    private final ServiceTypeService serviceTypes;
    private final TaskTypeService taskTypes;
    private final ActivityCodeService activityCodes;
    private final ConsumableItemService consumableItems;
    private final AuditService audit;
    private final LookupService lookups;
    private final ItemTypeService itemTypes;

    public TemplateService(JsonMapper json, AssetTypeService types, PositionService positions,
                           ServiceTypeService serviceTypes, TaskTypeService taskTypes, ActivityCodeService activityCodes,
                           ConsumableItemService consumableItems, AuditService audit, LookupService lookups,
                           ItemTypeService itemTypes) {
        this.lookups = lookups;
        this.itemTypes = itemTypes;
        this.taskTypes = taskTypes;
        this.activityCodes = activityCodes;
        this.consumableItems = consumableItems;
        this.json = json;
        this.types = types;
        this.positions = positions;
        this.serviceTypes = serviceTypes;
        this.audit = audit;
    }

    /** Шаблон у списку вибору: ключ і назва за мовами. */
    public record TemplateSummary(@jakarta.validation.constraints.NotNull String key,
                                  @jakarta.validation.constraints.NotNull Map<String, String> name) {
    }

    /** Усі шаблони з resources/templates, за ключем. */
    public List<TemplateSummary> list() {
        try {
            Resource[] resources = new PathMatchingResourcePatternResolver().getResources("classpath:templates/*.json");
            List<TemplateSummary> result = new ArrayList<>();
            for (Resource resource : resources) {
                try (InputStream in = resource.getInputStream()) {
                    TemplateDefinition template = json.readValue(in, TemplateDefinition.class);
                    result.add(new TemplateSummary(template.key(), template.name()));
                }
            }
            result.sort(java.util.Comparator.comparing(TemplateSummary::key));
            return result;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot list templates", e);
        }
    }

    public TemplateDefinition load(String key) {
        if (key == null || !KEY.matcher(key).matches()) {
            throw ApiException.validation("templateKey", "unknown_template");
        }
        ClassPathResource resource = new ClassPathResource("templates/" + key + ".json");
        if (!resource.exists()) {
            throw ApiException.validation("templateKey", "unknown_template");
        }
        try (InputStream in = resource.getInputStream()) {
            return json.readValue(in, TemplateDefinition.class);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read template " + key, e);
        }
    }

    public InstallTemplateResponse install(String key) {
        TemplateDefinition template = load(key);
        List<String> installed = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (AssetTypeRequest type : template.assetTypes()) {
            if (types.findByCode(type.code()).isPresent()) {
                skipped.add(type.code());
            } else {
                // Послуги — після типів послуг (посилаються на них за кодом)
                types.create(new AssetTypeRequest(type.code(), type.name(), type.category(), type.fields(), type.statuses(),
                        type.allowedChildTypes(), type.checklist(), null, type.shiftReport()), key);
                installed.add(type.code());
            }
        }
        List<String> installedPositions = new ArrayList<>();
        for (PositionRequest position : template.positions() == null ? List.<PositionRequest>of() : template.positions()) {
            if (positions.findByCode(position.code()).isEmpty()) {
                positions.create(position, key);
                installedPositions.add(position.code());
            }
        }
        // Спершу типи задач: тип послуги посилається на тип своєї головної задачі
        List<String> installedTaskTypes = new ArrayList<>();
        for (TaskTypeRequest taskType : template.taskTypes() == null ? List.<TaskTypeRequest>of() : template.taskTypes()) {
            if (taskTypes.findByCode(taskType.code()).isEmpty()) {
                taskTypes.create(taskType, key);
                installedTaskTypes.add(taskType.code());
            }
        }
        List<String> installedServiceTypes = new ArrayList<>();
        for (TemplateServiceType serviceType : template.serviceTypes() == null ? List.<TemplateServiceType>of() : template.serviceTypes()) {
            if (serviceTypes.findByCode(serviceType.code()).isEmpty()) {
                UUID taskTypeId = serviceType.taskType() == null ? null
                        : taskTypes.findByCode(serviceType.taskType())
                                // Тип задачі вже головний для іншого типу послуги (1 : 1) — новий парний тип
                                .filter(t -> t.serviceTypeId() == null).map(t -> t.id()).orElse(null);
                serviceTypes.create(new ServiceTypeRequest(serviceType.code(), serviceType.name(),
                        serviceType.fields() == null ? List.of() : serviceType.fields(), taskTypeId, serviceType.unit()), key);
                installedServiceTypes.add(serviceType.code());
            }
        }
        // Типи послуг робочих одиниць (лише для щойно встановлених типів)
        for (AssetTypeRequest type : template.assetTypes()) {
            if (installed.contains(type.code()) && type.services() != null && !type.services().isEmpty()) {
                types.findByCode(type.code()).ifPresent(t -> types.saveServices(t.id(), t.category(), type.services()));
            }
        }
        // Довідники — до типів елементів (поле «довідник» посилається на код довідника)
        for (TemplateLookupList list : template.lookupLists() == null ? List.<TemplateLookupList>of() : template.lookupLists()) {
            if (lookups.findByCode(list.code()).isEmpty()) {
                UUID listId = lookups.create(new LookupListRequest(list.code(), list.name()), key).id();
                addLookupValues(listId, null, list.values());
            }
        }
        List<String> installedItemTypes = new ArrayList<>();
        for (ItemTypeRequest itemType : template.itemTypes() == null ? List.<ItemTypeRequest>of() : template.itemTypes()) {
            if (itemTypes.findByCode(itemType.code()).isEmpty()) {
                itemTypes.create(itemType, key);
                installedItemTypes.add(itemType.code());
            }
        }
        List<String> installedCodes = new ArrayList<>();
        for (ActivityCodeRequest code : template.activityCodes() == null ? List.<ActivityCodeRequest>of() : template.activityCodes()) {
            if (activityCodes.findByCode(code.code()).isEmpty()) {
                activityCodes.create(code, key);
                installedCodes.add(code.code());
            }
        }
        List<String> installedItems = new ArrayList<>();
        for (ConsumableItemRequest item : template.consumableItems() == null ? List.<ConsumableItemRequest>of() : template.consumableItems()) {
            if (consumableItems.findByCode(item.code()).isEmpty()) {
                consumableItems.create(item, key);
                installedItems.add(item.code());
            }
        }
        audit.record("template", key, "install", Map.of("installed", installed, "skipped", skipped,
                "positions", installedPositions, "serviceTypes", installedServiceTypes, "taskTypes", installedTaskTypes,
                "activityCodes", installedCodes, "consumableItems", installedItems, "itemTypes", installedItemTypes));
        return new InstallTemplateResponse(installed, skipped, installedPositions, installedServiceTypes,
                installedTaskTypes);
    }

    private void addLookupValues(UUID listId, UUID parentId, List<TemplateLookupValue> values) {
        if (values == null) {
            return;
        }
        for (TemplateLookupValue value : values) {
            var list = lookups.addValue(listId, new LookupValueRequest(parentId, value.code(), value.label(), null, true));
            UUID id = list.values().stream().filter(v -> v.code().equals(value.code())).findFirst().orElseThrow().id();
            addLookupValues(listId, id, value.children());
        }
    }
}
