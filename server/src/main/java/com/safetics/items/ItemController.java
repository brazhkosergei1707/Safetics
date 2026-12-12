package com.safetics.items;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.safetics.core.web.ApiException;
import com.safetics.items.ItemDtos.ItemCreateRequest;
import com.safetics.items.ItemDtos.ItemDetail;
import com.safetics.items.ItemDtos.ItemPage;
import com.safetics.items.ItemDtos.ItemTypeRequest;
import com.safetics.items.ItemDtos.ItemTypeView;
import com.safetics.items.ItemDtos.ItemUpdateRequest;
import com.safetics.items.ItemDtos.ItemView;
import com.safetics.items.ItemDtos.LookupListRequest;
import com.safetics.items.ItemDtos.LookupListView;
import com.safetics.items.ItemDtos.LookupValueRequest;
import com.safetics.items.ItemService.ItemFilter;

import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Елементи, їх типи й довідники. Типи й довідники бачать усі учасники компанії, змінює catalog.manage.
 * Елементи — item.view (працівники) або item.view_client (портал, лише типи «видно замовнику»); область — RLS.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "items")
public class ItemController {

    private final ItemService items;
    private final ItemTypeService types;
    private final LookupService lookups;
    private final ItemExport export;

    public ItemController(ItemService items, ItemTypeService types, LookupService lookups, ItemExport export) {
        this.items = items;
        this.types = types;
        this.lookups = lookups;
        this.export = export;
    }

    // ---------------------------------------------------------------- довідники

    @GetMapping("/lookup-lists")
    public List<LookupListView> lookupLists() {
        return lookups.list();
    }

    @PostMapping("/lookup-lists")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('catalog.manage')")
    public LookupListView createLookupList(@Valid @RequestBody LookupListRequest request) {
        return lookups.create(request, null);
    }

    @PutMapping("/lookup-lists/{id}")
    @PreAuthorize("hasAuthority('catalog.manage')")
    public LookupListView updateLookupList(@PathVariable("id") UUID id, @Valid @RequestBody LookupListRequest request) {
        return lookups.update(id, request);
    }

    @PostMapping("/lookup-lists/{id}/values")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('catalog.manage')")
    public LookupListView addLookupValue(@PathVariable("id") UUID id, @Valid @RequestBody LookupValueRequest request) {
        return lookups.addValue(id, request);
    }

    @PutMapping("/lookup-values/{id}")
    @PreAuthorize("hasAuthority('catalog.manage')")
    public LookupListView updateLookupValue(@PathVariable("id") UUID id, @Valid @RequestBody LookupValueRequest request) {
        return lookups.updateValue(id, request);
    }

    // ---------------------------------------------------------------- типи

    @GetMapping("/item-types")
    public List<ItemTypeView> itemTypes(
            @RequestParam(name = "includeArchived", defaultValue = "false") boolean includeArchived) {
        // Портал бачить лише типи «видно замовнику»
        List<ItemTypeView> all = types.list(includeArchived);
        return ItemService.hasAuthority("item.view") || ItemService.hasAuthority("catalog.manage")
                ? all
                : all.stream().filter(ItemTypeView::clientVisible).toList();
    }

    @PostMapping("/item-types")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('catalog.manage')")
    public ItemTypeView createItemType(@Valid @RequestBody ItemTypeRequest request) {
        return types.create(request, null);
    }

    @PutMapping("/item-types/{id}")
    @PreAuthorize("hasAuthority('catalog.manage')")
    public ItemTypeView updateItemType(@PathVariable("id") UUID id, @Valid @RequestBody ItemTypeRequest request) {
        return types.update(id, request);
    }

    @PostMapping("/item-types/{id}/archive")
    @PreAuthorize("hasAuthority('catalog.manage')")
    public ItemTypeView archiveItemType(@PathVariable("id") UUID id) {
        return types.setArchived(id, true);
    }

    @PostMapping("/item-types/{id}/restore")
    @PreAuthorize("hasAuthority('catalog.manage')")
    public ItemTypeView restoreItemType(@PathVariable("id") UUID id) {
        return types.setArchived(id, false);
    }

    // ---------------------------------------------------------------- елементи

    @GetMapping("/items")
    @PreAuthorize("hasAuthority('item.view') or hasAuthority('item.view_client')")
    public ItemPage list(
            @RequestParam(name = "typeId", required = false) UUID typeId,
            @RequestParam(name = "projectId", required = false) UUID projectId,
            @RequestParam(name = "serviceId", required = false) UUID serviceId,
            @RequestParam(name = "taskId", required = false) UUID taskId,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "from", required = false) LocalDate from,
            @RequestParam(name = "to", required = false) LocalDate to,
            @RequestParam(name = "field", required = false) String field,
            @RequestParam(name = "value", required = false) String value,
            @RequestParam(name = "q", required = false) String query,
            @RequestParam(name = "limit", defaultValue = "100") int limit,
            @RequestParam(name = "offset", defaultValue = "0") int offset) {
        return items.list(new ItemFilter(typeId, projectId, serviceId, taskId, status, from, to, field, value, query,
                limit, offset));
    }

    /** CSV / XLSX / GeoJSON за тими самими фільтрами; lang — мова назв (типи, статуси, довідники). */
    @GetMapping("/items/export")
    @PreAuthorize("hasAuthority('item.view') or hasAuthority('item.view_client')")
    public ResponseEntity<byte[]> export(
            @RequestParam(name = "format", defaultValue = "csv") String format,
            @RequestParam(name = "typeId", required = false) UUID typeId,
            @RequestParam(name = "projectId", required = false) UUID projectId,
            @RequestParam(name = "serviceId", required = false) UUID serviceId,
            @RequestParam(name = "taskId", required = false) UUID taskId,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "from", required = false) LocalDate from,
            @RequestParam(name = "to", required = false) LocalDate to,
            @RequestParam(name = "field", required = false) String field,
            @RequestParam(name = "value", required = false) String value,
            @RequestParam(name = "q", required = false) String query,
            @RequestParam(name = "lang", required = false) String lang,
            @RequestHeader(name = "Accept-Language", required = false) String acceptLanguage) {
        if (!List.of("csv", "xlsx", "geojson").contains(format)) {
            throw ApiException.validation("format", "invalid_option");
        }
        String language = lang != null && !lang.isBlank() ? lang
                : acceptLanguage != null && acceptLanguage.length() >= 2 ? acceptLanguage.substring(0, 2) : "en";
        ItemExport.File file = export.export(items.all(new ItemFilter(typeId, projectId, serviceId, taskId, status, from,
                to, field, value, query, 10_000, 0)), format, language);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.name()).build().toString())
                .contentType(MediaType.parseMediaType(file.contentType()))
                .body(file.content());
    }

    @GetMapping("/items/{id}")
    @PreAuthorize("hasAuthority('item.view') or hasAuthority('item.view_client')")
    public ItemDetail get(@PathVariable("id") UUID id) {
        return items.detail(id);
    }

    @PutMapping("/items/{id}")
    @PreAuthorize("hasAuthority('item.view')")
    public ItemView update(@PathVariable("id") UUID id, @Valid @RequestBody ItemUpdateRequest request) {
        return items.update(id, request);
    }

    @PostMapping("/tasks/{taskId}/items")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('item.view')")
    public ItemView createForTask(@PathVariable("taskId") UUID taskId, @Valid @RequestBody ItemCreateRequest request) {
        return items.createForTask(taskId, request);
    }

    @PostMapping("/services/{serviceId}/items")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('item.view')")
    public ItemView createForService(@PathVariable("serviceId") UUID serviceId,
                                     @Valid @RequestBody ItemCreateRequest request) {
        return items.createForService(serviceId, request);
    }
}
