package com.safetics.reports;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.safetics.core.web.ApiException;
import com.safetics.projects.ProjectDtos.ProjectView;
import com.safetics.projects.ProjectService;
import com.safetics.reports.ReportCatalogDtos.ActivityCodeRequest;
import com.safetics.reports.ReportCatalogDtos.ActivityCodeView;
import com.safetics.reports.ReportCatalogDtos.ConsumableItemRequest;
import com.safetics.reports.ReportCatalogDtos.ConsumableItemView;
import com.safetics.reports.ReportCatalogDtos.ProjectCodesRequest;

import io.swagger.v3.oas.annotations.tags.Tag;

/** Довідники рапорту: перегляд — усі учасники компанії, зміни — catalog.manage. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "report-catalogs")
public class ReportCatalogController {

    private final ActivityCodeService codes;
    private final ConsumableItemService items;
    private final ProjectService projects;

    public ReportCatalogController(ActivityCodeService codes, ConsumableItemService items, ProjectService projects) {
        this.codes = codes;
        this.items = items;
        this.projects = projects;
    }

    // ---------------------------------------------------------------- коди операцій проєкту

    /** Коди проєкту: їх можна обирати в рапортах проєкту. Бачать усі, хто бачить проєкт. */
    @GetMapping("/projects/{projectId}/activity-codes")
    public List<ActivityCodeView> projectCodes(@PathVariable("projectId") UUID projectId) {
        projects.get(projectId);
        return codes.listForProject(projectId);
    }

    /** Додати коди з довідника компанії: ті, хто керує проєктом (менеджер свого проєкту, ГМ, керівник, адмін). */
    @PostMapping("/projects/{projectId}/activity-codes")
    @PreAuthorize("hasAuthority('project.manage')")
    public List<ActivityCodeView> addProjectCodes(@PathVariable("projectId") UUID projectId,
                                                  @Valid @RequestBody ProjectCodesRequest request) {
        openProject(projectId);
        codes.addToProject(projectId, request.codeIds());
        return codes.listForProject(projectId);
    }

    @DeleteMapping("/projects/{projectId}/activity-codes/{codeId}")
    @PreAuthorize("hasAuthority('project.manage')")
    public List<ActivityCodeView> removeProjectCode(@PathVariable("projectId") UUID projectId,
                                                    @PathVariable("codeId") UUID codeId) {
        openProject(projectId);
        codes.removeFromProject(projectId, codeId);
        return codes.listForProject(projectId);
    }

    private void openProject(UUID projectId) {
        ProjectView project = projects.get(projectId);
        if ("closed".equals(project.status())) {
            throw ApiException.conflict("project_closed");
        }
    }

    @GetMapping("/activity-codes")
    public List<ActivityCodeView> codes(@RequestParam(name = "includeArchived", defaultValue = "false") boolean includeArchived) {
        return codes.list(includeArchived);
    }

    @PostMapping("/activity-codes")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('catalog.manage')")
    public ActivityCodeView createCode(@Valid @RequestBody ActivityCodeRequest request) {
        return codes.create(request, null);
    }

    @PutMapping("/activity-codes/{id}")
    @PreAuthorize("hasAuthority('catalog.manage')")
    public ActivityCodeView updateCode(@PathVariable("id") UUID id, @Valid @RequestBody ActivityCodeRequest request) {
        return codes.update(id, request);
    }

    @PostMapping("/activity-codes/{id}/archive")
    @PreAuthorize("hasAuthority('catalog.manage')")
    public ActivityCodeView archiveCode(@PathVariable("id") UUID id) {
        return codes.setArchived(id, true);
    }

    @PostMapping("/activity-codes/{id}/restore")
    @PreAuthorize("hasAuthority('catalog.manage')")
    public ActivityCodeView restoreCode(@PathVariable("id") UUID id) {
        return codes.setArchived(id, false);
    }

    @GetMapping("/consumable-items")
    public List<ConsumableItemView> items(@RequestParam(name = "includeArchived", defaultValue = "false") boolean includeArchived) {
        return items.list(includeArchived);
    }

    /** Шаблон імпорту позицій (з наявними позиціями); format: xlsx / csv. */
    @GetMapping("/consumable-items/import-template")
    @PreAuthorize("hasAuthority('catalog.manage')")
    public org.springframework.http.ResponseEntity<byte[]> itemsTemplate(
            @RequestParam(name = "lang", defaultValue = "uk") String lang,
            @RequestParam(name = "format", defaultValue = "xlsx") String format) {
        return com.safetics.core.export.TableImport.download(items.template(lang, format));
    }

    /** Імпорт позицій з XLSX / CSV: dryRun — лише перевірка; інакше записуються рядки без помилок. */
    @PostMapping(path = "/consumable-items/import", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('catalog.manage')")
    public com.safetics.core.export.ImportDtos.ImportResult importItems(
            @RequestParam("file") org.springframework.web.multipart.MultipartFile file,
            @RequestParam(name = "dryRun", defaultValue = "true") boolean dryRun,
            @RequestParam(name = "lang", defaultValue = "uk") String lang) {
        return items.importItems(com.safetics.core.export.TableImport.read(file), lang, dryRun);
    }

    @PostMapping("/consumable-items")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('catalog.manage')")
    public ConsumableItemView createItem(@Valid @RequestBody ConsumableItemRequest request) {
        return items.create(request, null);
    }

    @PutMapping("/consumable-items/{id}")
    @PreAuthorize("hasAuthority('catalog.manage')")
    public ConsumableItemView updateItem(@PathVariable("id") UUID id, @Valid @RequestBody ConsumableItemRequest request) {
        return items.update(id, request);
    }

    @PostMapping("/consumable-items/{id}/archive")
    @PreAuthorize("hasAuthority('catalog.manage')")
    public ConsumableItemView archiveItem(@PathVariable("id") UUID id) {
        return items.setArchived(id, true);
    }

    @PostMapping("/consumable-items/{id}/restore")
    @PreAuthorize("hasAuthority('catalog.manage')")
    public ConsumableItemView restoreItem(@PathVariable("id") UUID id) {
        return items.setArchived(id, false);
    }
}
