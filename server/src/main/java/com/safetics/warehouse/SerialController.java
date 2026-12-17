package com.safetics.warehouse;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.safetics.core.export.TableExport;
import com.safetics.core.web.ApiException;
import com.safetics.warehouse.WarehouseDtos.SerialEventView;
import com.safetics.warehouse.WarehouseDtos.SerialGenerateRequest;
import com.safetics.warehouse.WarehouseDtos.SerialInstallRequest;
import com.safetics.warehouse.WarehouseDtos.SerialRemoveRequest;
import com.safetics.warehouse.WarehouseDtos.SerialUnitView;
import com.safetics.warehouse.WarehouseDtos.SerialWriteOffRequest;

import io.swagger.v3.oas.annotations.tags.Tag;

/** Серійні одиниці: перегляд — warehouse.view / warehouse.project; встановлення, зняття, списання — warehouse.serial. */
@RestController
@RequestMapping("/api/v1/stock/serials")
@Tag(name = "warehouse")
public class SerialController {

    private final SerialService serials;
    private final com.safetics.projects.ProjectService projects;

    public SerialController(SerialService serials, com.safetics.projects.ProjectService projects) {
        this.serials = serials;
        this.projects = projects;
    }

    /** projectId — на складах проєкту або на обладнанні проєкту (без «Склад: перегляд» — обов'язково). */
    @GetMapping
    @PreAuthorize("hasAnyAuthority('warehouse.view', 'warehouse.project')")
    public List<SerialUnitView> list(@RequestParam(name = "status", required = false) String status,
                                     @RequestParam(name = "itemId", required = false) UUID itemId,
                                     @RequestParam(name = "warehouseId", required = false) UUID warehouseId,
                                     @RequestParam(name = "assetId", required = false) UUID assetId,
                                     @RequestParam(name = "q", required = false) String q,
                                     @RequestParam(name = "projectId", required = false) UUID projectId) {
        if (!WarehouseController.has("warehouse.view")) {
            if (projectId == null) {
                throw ApiException.validation("projectId", "required");
            }
            projects.get(projectId);
        }
        return serials.list(status, itemId, warehouseId, assetId, q, projectId);
    }

    @GetMapping("/{id}/history")
    @PreAuthorize("hasAuthority('warehouse.view')")
    public List<SerialEventView> history(@PathVariable UUID id) {
        return serials.history(id);
    }

    @GetMapping("/{id}/resource")
    @PreAuthorize("hasAuthority('warehouse.view')")
    public WarehouseDtos.SerialResourceRow resource(@PathVariable UUID id) {
        return serials.resource(id);
    }

    /** Ресурс: встановлені зараз і списані за період (без дат — останні 90 днів). */
    @GetMapping("/resource")
    @PreAuthorize("hasAuthority('warehouse.view')")
    public List<WarehouseDtos.SerialResourceRow> resourceReport(
            @RequestParam(name = "itemId", required = false) UUID itemId,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        LocalDate end = to == null ? LocalDate.now() : to;
        return serials.resourceReport(itemId, from == null ? end.minusDays(90) : from, end);
    }

    @GetMapping("/resource/export")
    @PreAuthorize("hasAuthority('warehouse.view')")
    public ResponseEntity<byte[]> exportResource(
            @RequestParam(name = "format", defaultValue = "xlsx") String format,
            @RequestParam(name = "lang", defaultValue = "uk") String lang,
            @RequestParam(name = "itemId", required = false) UUID itemId,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        if (!"csv".equals(format) && !"xlsx".equals(format)) {
            throw ApiException.validation("format", "invalid_option");
        }
        boolean uk = !"en".equals(lang);
        List<String> header = uk
                ? List.of("Номер", "Позиція", "Статус", "Обладнання", "Встановлено", "Списано", "Змін", "Метрів")
                : List.of("Serial", "Item", "Status", "Equipment", "Installed", "Written off", "Shifts", "Metres");
        List<List<Object>> rows = new ArrayList<>();
        for (WarehouseDtos.SerialResourceRow r : resourceReport(itemId, from, to)) {
            String name = r.itemName().getOrDefault(lang, r.itemName().values().stream().findFirst().orElse(r.itemCode()));
            String status = switch (r.status()) {
                case "installed" -> uk ? "Встановлено" : "Installed";
                case "written_off" -> uk ? "Списано" : "Written off";
                case "in_transit" -> uk ? "В дорозі" : "In transit";
                default -> uk ? "На складі" : "In stock";
            };
            rows.add(List.of(r.serialNo(), name, status, r.assetCode() == null ? "" : r.assetCode(),
                    r.firstInstalledOn() == null ? "" : r.firstInstalledOn().toString(),
                    r.writtenOffOn() == null ? "" : r.writtenOffOn().toString(), r.shifts(), r.metres()));
        }
        TableExport.File file = TableExport.file(new TableExport.Table(header, rows), format, "safetics-serial-resource",
                uk ? "Ресурс" : "Resource");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.name()).build().toString())
                .contentType(MediaType.parseMediaType(file.contentType()))
                .body(file.content());
    }

    /** Вільні номери «КОД-0001» для надходження без заводських номерів (нічого не записує). */
    @PostMapping("/generate")
    @PreAuthorize("hasAuthority('warehouse.receipt')")
    public List<String> generate(@Valid @RequestBody SerialGenerateRequest request) {
        return serials.generate(request.itemId(), request.count());
    }

    @PostMapping("/{id}/install")
    @PreAuthorize("hasAuthority('warehouse.serial')")
    public SerialUnitView install(@PathVariable UUID id, @Valid @RequestBody SerialInstallRequest request) {
        return serials.install(id, request);
    }

    @PostMapping("/{id}/remove")
    @PreAuthorize("hasAuthority('warehouse.serial')")
    public SerialUnitView remove(@PathVariable UUID id, @Valid @RequestBody SerialRemoveRequest request) {
        return serials.remove(id, request);
    }

    @PostMapping("/{id}/write-off")
    @PreAuthorize("hasAuthority('warehouse.serial')")
    public SerialUnitView writeOff(@PathVariable UUID id, @Valid @RequestBody SerialWriteOffRequest request) {
        return serials.writeOff(id, request);
    }
}
