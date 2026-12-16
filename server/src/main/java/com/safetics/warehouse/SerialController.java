package com.safetics.warehouse;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.safetics.warehouse.WarehouseDtos.SerialEventView;
import com.safetics.warehouse.WarehouseDtos.SerialGenerateRequest;
import com.safetics.warehouse.WarehouseDtos.SerialInstallRequest;
import com.safetics.warehouse.WarehouseDtos.SerialRemoveRequest;
import com.safetics.warehouse.WarehouseDtos.SerialUnitView;
import com.safetics.warehouse.WarehouseDtos.SerialWriteOffRequest;

import io.swagger.v3.oas.annotations.tags.Tag;

/** Серійні одиниці: перегляд — warehouse.view; встановлення, зняття, списання — warehouse.manage. */
@RestController
@RequestMapping("/api/v1/stock/serials")
@Tag(name = "warehouse")
public class SerialController {

    private final SerialService serials;

    public SerialController(SerialService serials) {
        this.serials = serials;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('warehouse.view')")
    public List<SerialUnitView> list(@RequestParam(name = "status", required = false) String status,
                                     @RequestParam(name = "itemId", required = false) UUID itemId,
                                     @RequestParam(name = "warehouseId", required = false) UUID warehouseId,
                                     @RequestParam(name = "assetId", required = false) UUID assetId,
                                     @RequestParam(name = "q", required = false) String q) {
        return serials.list(status, itemId, warehouseId, assetId, q);
    }

    @GetMapping("/{id}/history")
    @PreAuthorize("hasAuthority('warehouse.view')")
    public List<SerialEventView> history(@PathVariable UUID id) {
        return serials.history(id);
    }

    /** Вільні номери «КОД-0001» для надходження без заводських номерів (нічого не записує). */
    @PostMapping("/generate")
    @PreAuthorize("hasAuthority('warehouse.manage')")
    public List<String> generate(@Valid @RequestBody SerialGenerateRequest request) {
        return serials.generate(request.itemId(), request.count());
    }

    @PostMapping("/{id}/install")
    @PreAuthorize("hasAuthority('warehouse.manage')")
    public SerialUnitView install(@PathVariable UUID id, @Valid @RequestBody SerialInstallRequest request) {
        return serials.install(id, request);
    }

    @PostMapping("/{id}/remove")
    @PreAuthorize("hasAuthority('warehouse.manage')")
    public SerialUnitView remove(@PathVariable UUID id, @Valid @RequestBody SerialRemoveRequest request) {
        return serials.remove(id, request);
    }

    @PostMapping("/{id}/write-off")
    @PreAuthorize("hasAuthority('warehouse.manage')")
    public SerialUnitView writeOff(@PathVariable UUID id, @Valid @RequestBody SerialWriteOffRequest request) {
        return serials.writeOff(id, request);
    }
}
