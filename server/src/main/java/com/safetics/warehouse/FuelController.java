package com.safetics.warehouse;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.safetics.core.export.TableExport;
import com.safetics.core.web.ApiException;
import com.safetics.warehouse.FuelDtos.FuelNormRequest;
import com.safetics.warehouse.FuelDtos.FuelNormView;
import com.safetics.warehouse.FuelDtos.FuelRow;

import io.swagger.v3.oas.annotations.tags.Tag;

/** Контроль палива: перегляд — warehouse.view; норми — warehouse.manage. */
@RestController
@RequestMapping("/api/v1/fuel")
@Tag(name = "warehouse")
public class FuelController {

    private final FuelService fuel;

    public FuelController(FuelService fuel) {
        this.fuel = fuel;
    }

    @GetMapping("/norms")
    @PreAuthorize("hasAuthority('warehouse.view')")
    public List<FuelNormView> norms() {
        return fuel.norms();
    }

    @PutMapping("/norms")
    @PreAuthorize("hasAuthority('warehouse.manage')")
    public FuelNormView saveNorm(@Valid @RequestBody FuelNormRequest request) {
        return fuel.saveNorm(request);
    }

    @DeleteMapping("/norms/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('warehouse.manage')")
    public void deleteNorm(@PathVariable UUID id) {
        fuel.deleteNorm(id);
    }

    /** Норма / факт за поданими рапортами; без дат — останні 30 днів. */
    @GetMapping("/report")
    @PreAuthorize("hasAuthority('warehouse.view')")
    public List<FuelRow> report(
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "projectId", required = false) UUID projectId,
            @RequestParam(name = "assetId", required = false) UUID assetId) {
        return fuel.report(from, to, projectId, assetId);
    }

    @GetMapping("/report/export")
    @PreAuthorize("hasAuthority('warehouse.view')")
    public ResponseEntity<byte[]> export(
            @RequestParam(name = "format", defaultValue = "xlsx") String format,
            @RequestParam(name = "lang", defaultValue = "uk") String lang,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "projectId", required = false) UUID projectId,
            @RequestParam(name = "assetId", required = false) UUID assetId) {
        if (!"csv".equals(format) && !"xlsx".equals(format)) {
            throw ApiException.validation("format", "invalid_option");
        }
        boolean uk = !"en".equals(lang);
        List<String> header = uk
                ? List.of("Дата", "Зміна", "Проєкт", "Обладнання", "Мотогодини", "Норма, л", "Факт, л", "Відхилення, л",
                "Відхилення, %", "Допуск, %", "Понад допуск")
                : List.of("Date", "Shift", "Project", "Equipment", "Engine hours", "Norm, l", "Actual, l", "Deviation, l",
                "Deviation, %", "Tolerance, %", "Exceeded");
        List<List<Object>> rows = new ArrayList<>();
        for (FuelRow r : fuel.report(from, to, projectId, assetId)) {
            rows.add(List.of(r.shiftDate().toString(), r.shiftName(), r.projectCode(),
                    r.assetCode() + (r.assetName() == null ? "" : " " + r.assetName()),
                    r.engineHours() == null ? "" : r.engineHours(), r.expected() == null ? "" : r.expected(), r.fact(),
                    r.deviation() == null ? "" : r.deviation(), r.deviationPct() == null ? "" : r.deviationPct(),
                    r.tolerancePct(), r.exceeded() ? (uk ? "так" : "yes") : ""));
        }
        TableExport.File file = TableExport.file(new TableExport.Table(header, rows), format, "safetics-fuel",
                uk ? "Паливо" : "Fuel");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.name()).build().toString())
                .contentType(MediaType.parseMediaType(file.contentType()))
                .body(file.content());
    }
}
