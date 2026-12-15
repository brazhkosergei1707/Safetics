package com.safetics.reports;

import java.time.LocalDate;
import java.util.UUID;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.safetics.core.export.TableExport;
import com.safetics.core.web.ApiException;
import com.safetics.reports.ServiceTypeReportDtos.ServiceTypeReportView;
import com.safetics.reports.SummaryDtos.SummaryView;

import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Зведені звіти по обладнанню: ті, хто бачить зміни (task.view), у межах своїх проєктів; портал
 * замовника (report.view) — проєкти свого замовника, лише метри, оплачувані години й обсяги.
 */
@RestController
@RequestMapping("/api/v1/reports")
@Tag(name = "reports")
@PreAuthorize("hasAuthority('task.view') or hasAuthority('report.view')")
public class SummaryController {

    private final SummaryService summaries;
    private final ServiceTypeReportService serviceTypes;

    public SummaryController(SummaryService summaries, ServiceTypeReportService serviceTypes) {
        this.summaries = summaries;
        this.serviceTypes = serviceTypes;
    }

    /** period: month / half_year / year; depthStep — крок діапазонів глибини, м. */
    @GetMapping("/summary")
    public SummaryView summary(
            @RequestParam(name = "projectId", required = false) UUID projectId,
            @RequestParam(name = "assetId", required = false) UUID assetId,
            @RequestParam(name = "from") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "period", defaultValue = "month") String period,
            @RequestParam(name = "depthStep", defaultValue = "100") int depthStep,
            @RequestParam(name = "includeDrafts", defaultValue = "false") boolean includeDrafts) {
        return summaries.summary(projectId, assetId, from, to, period, depthStep, includeDrafts);
    }

    /** Звіт «За типами послуг»: byCustomer — замовник × тип. */
    @GetMapping("/service-types")
    public ServiceTypeReportView serviceTypes(
            @RequestParam(name = "from") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "projectId", required = false) UUID projectId,
            @RequestParam(name = "customerId", required = false) UUID customerId,
            @RequestParam(name = "byCustomer", defaultValue = "false") boolean byCustomer,
            @RequestParam(name = "includeDrafts", defaultValue = "false") boolean includeDrafts) {
        return serviceTypes.report(from, to, projectId, customerId, byCustomer, includeDrafts);
    }

    /** Експорт зведення всіх типів послуг за період: format csv / xlsx, lang — мова заголовків. */
    @GetMapping("/service-types/export")
    public ResponseEntity<byte[]> exportServiceTypes(
            @RequestParam(name = "from") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "projectId", required = false) UUID projectId,
            @RequestParam(name = "customerId", required = false) UUID customerId,
            @RequestParam(name = "byCustomer", defaultValue = "false") boolean byCustomer,
            @RequestParam(name = "includeDrafts", defaultValue = "false") boolean includeDrafts,
            @RequestParam(name = "format", defaultValue = "csv") String format,
            @RequestParam(name = "lang", defaultValue = "uk") String lang) {
        return download(serviceTypes.exportSummary(from, to, projectId, customerId, byCustomer, includeDrafts, format(format), lang));
    }

    /** Експорт одного типу послуги: послуги з роботою чи завершенням у періоді, поля типу — колонки. */
    @GetMapping("/service-types/{id}/export")
    public ResponseEntity<byte[]> exportServiceType(
            @PathVariable("id") UUID id,
            @RequestParam(name = "from") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "projectId", required = false) UUID projectId,
            @RequestParam(name = "customerId", required = false) UUID customerId,
            @RequestParam(name = "includeDrafts", defaultValue = "false") boolean includeDrafts,
            @RequestParam(name = "format", defaultValue = "csv") String format,
            @RequestParam(name = "lang", defaultValue = "uk") String lang) {
        return download(serviceTypes.exportType(id, from, to, projectId, customerId, includeDrafts, format(format), lang));
    }

    private static String format(String format) {
        if (!"csv".equals(format) && !"xlsx".equals(format)) {
            throw ApiException.validation("format", "invalid_option");
        }
        return format;
    }

    private static ResponseEntity<byte[]> download(TableExport.File file) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.name()).build().toString())
                .contentType(MediaType.parseMediaType(file.contentType()))
                .body(file.content());
    }
}
