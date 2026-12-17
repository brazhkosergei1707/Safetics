package com.safetics.warehouse;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.format.annotation.DateTimeFormat;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.safetics.core.export.TableExport;
import com.safetics.core.web.ApiException;
import com.safetics.warehouse.WarehouseDtos.BalanceView;
import com.safetics.warehouse.WarehouseDtos.InventoryRequest;
import com.safetics.warehouse.WarehouseDtos.InventoryResult;
import com.safetics.warehouse.WarehouseDtos.MovementView;
import com.safetics.warehouse.WarehouseDtos.ReceiptRequest;
import com.safetics.warehouse.WarehouseDtos.WarehouseRequest;
import com.safetics.warehouse.WarehouseDtos.WarehouseView;

import io.swagger.v3.oas.annotations.tags.Tag;

/** Склад: усі склади — warehouse.view, склад проєкту — warehouse.project; дії — warehouse.request / receipt / transfer / inventory / serial; налаштування — warehouse.manage. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "warehouse")
public class WarehouseController {

    private final StockService stock;
    private final TransferService transfers;
    private final ForecastService forecast;
    private final com.safetics.projects.ProjectService projects;

    public WarehouseController(StockService stock, TransferService transfers, ForecastService forecast,
                               com.safetics.projects.ProjectService projects) {
        this.stock = stock;
        this.transfers = transfers;
        this.forecast = forecast;
        this.projects = projects;
    }

    // ---------------------------------------------------------------- прогноз

    /** Прогноз днів запасу; days — за скільки днів рахувати середню витрату (за замовчуванням 14). */
    @GetMapping("/stock/forecast")
    @PreAuthorize("hasAuthority('warehouse.view')")
    public List<WarehouseDtos.ForecastRow> forecast(@RequestParam(name = "warehouseId", required = false) UUID warehouseId,
                                                    @RequestParam(name = "projectId", required = false) UUID projectId,
                                                    @RequestParam(name = "days", defaultValue = "14") int days) {
        return forecast.forecast(warehouseId, projectId, days, null);
    }

    @GetMapping("/stock/policies")
    @PreAuthorize("hasAuthority('warehouse.view')")
    public List<WarehouseDtos.StockPolicyView> policies() {
        return forecast.policyList();
    }

    /** Термін поставки, страховий запас, мінімум: для компанії (без складу) або складу. */
    @PutMapping("/stock/policies")
    @PreAuthorize("hasAuthority('warehouse.manage')")
    public WarehouseDtos.StockPolicyView savePolicy(@Valid @RequestBody WarehouseDtos.StockPolicyRequest request) {
        return forecast.savePolicy(request);
    }

    // ---------------------------------------------------------------- переміщення й заявки

    /** projectId — переміщення зі складів проєкту або на них (без «усіх складів» — обов'язково). */
    @GetMapping("/stock/transfers")
    @PreAuthorize("hasAnyAuthority('warehouse.view', 'warehouse.project')")
    public List<WarehouseDtos.TransferView> transfers(@RequestParam(name = "status", required = false) String status,
                                                      @RequestParam(name = "projectId", required = false) UUID projectId) {
        requireScope(projectId);
        return transfers.transfers(status, projectId);
    }

    @PostMapping("/stock/transfers")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('warehouse.transfer')")
    public WarehouseDtos.TransferView send(@Valid @RequestBody WarehouseDtos.TransferRequest request) {
        requireCentral(request.fromWarehouseId());
        requireCentral(request.toWarehouseId());
        return transfers.send(request);
    }

    /** Отримати: «Переміщення» або «Склад проєкту» — на склад видимого проєкту; на центральний — ще «Усі склади». */
    @PostMapping("/stock/transfers/{id}/receive")
    @PreAuthorize("hasAnyAuthority('warehouse.transfer', 'warehouse.project')")
    public WarehouseDtos.TransferView receive(@PathVariable("id") UUID id, @Valid @RequestBody WarehouseDtos.ReceiveRequest request) {
        requireCentral(transfers.transfer(id).toWarehouseId());
        WarehouseDtos.TransferView result = transfers.receive(id, request);
        return result;
    }

    @PostMapping("/stock/transfers/{id}/cancel")
    @PreAuthorize("hasAuthority('warehouse.transfer')")
    public WarehouseDtos.TransferView cancelTransfer(@PathVariable("id") UUID id) {
        requireCentral(transfers.transfer(id).fromWarehouseId());
        return transfers.cancel(id);
    }

    /** status: open — створені, в роботі й частково виконані; порожньо — усі. */
    @GetMapping("/stock/requests")
    @PreAuthorize("hasAnyAuthority('warehouse.view', 'warehouse.project')")
    public List<WarehouseDtos.SupplyRequestView> requests(@RequestParam(name = "status", required = false) String status,
                                                          @RequestParam(name = "projectId", required = false) UUID projectId) {
        requireScope(projectId);
        return transfers.requests(status, projectId);
    }

    /** Відповідальні за заявку (з «Склад: надходження»); preferred — комірник / менеджер проєкту складу. */
    @GetMapping("/stock/requests/assignees")
    @PreAuthorize("hasAnyAuthority('warehouse.view', 'warehouse.project')")
    public List<WarehouseDtos.SupplyAssigneeView> requestAssignees(@RequestParam(name = "warehouseId", required = false) UUID warehouseId) {
        return transfers.assignees(warehouseId);
    }

    /** Заявку на склад видимого проєкту створює кожен з «Склад: перегляд» або «Склад проєкту». */
    @PostMapping("/stock/requests")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyAuthority('warehouse.view', 'warehouse.project')")
    public WarehouseDtos.SupplyRequestView createRequest(@Valid @RequestBody WarehouseDtos.SupplyRequestCreate request) {
        return transfers.createRequest(request);
    }

    @PostMapping("/stock/requests/{id}/start")
    @PreAuthorize("hasAuthority('warehouse.request')")
    public WarehouseDtos.SupplyRequestView startRequest(@PathVariable("id") UUID id) {
        return transfers.setRequestStatus(id, "in_progress");
    }

    @PostMapping("/stock/requests/{id}/cancel")
    @PreAuthorize("hasAuthority('warehouse.request')")
    public WarehouseDtos.SupplyRequestView cancelRequest(@PathVariable("id") UUID id) {
        return transfers.setRequestStatus(id, "cancelled");
    }

    @GetMapping("/warehouses")
    @PreAuthorize("hasAnyAuthority('warehouse.view', 'warehouse.project')")
    public List<WarehouseView> warehouses(@RequestParam(name = "includeArchived", defaultValue = "false") boolean includeArchived,
                                          @RequestParam(name = "projectId", required = false) UUID projectId) {
        requireScope(projectId);
        return stock.warehouses(includeArchived, projectId);
    }

    @PostMapping("/warehouses")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('warehouse.manage')")
    public WarehouseView create(@Valid @RequestBody WarehouseRequest request) {
        return stock.create(request);
    }

    @PutMapping("/warehouses/{id}")
    @PreAuthorize("hasAuthority('warehouse.manage')")
    public WarehouseView update(@PathVariable("id") UUID id, @Valid @RequestBody WarehouseRequest request) {
        return stock.update(id, request);
    }

    @PostMapping("/warehouses/{id}/archive")
    @PreAuthorize("hasAuthority('warehouse.manage')")
    public WarehouseView archive(@PathVariable("id") UUID id) {
        return stock.setArchived(id, true);
    }

    @PostMapping("/warehouses/{id}/restore")
    @PreAuthorize("hasAuthority('warehouse.manage')")
    public WarehouseView restore(@PathVariable("id") UUID id) {
        return stock.setArchived(id, false);
    }

    @GetMapping("/stock/balances")
    @PreAuthorize("hasAnyAuthority('warehouse.view', 'warehouse.project')")
    public List<BalanceView> balances(@RequestParam(name = "warehouseId", required = false) UUID warehouseId,
                                      @RequestParam(name = "projectId", required = false) UUID projectId,
                                      @RequestParam(name = "itemId", required = false) UUID itemId) {
        requireScope(projectId);
        return stock.balances(warehouseId, projectId, itemId);
    }

    @GetMapping("/stock/movements")
    @PreAuthorize("hasAnyAuthority('warehouse.view', 'warehouse.project')")
    public List<MovementView> movements(
            @RequestParam(name = "warehouseId", required = false) UUID warehouseId,
            @RequestParam(name = "projectId", required = false) UUID projectId,
            @RequestParam(name = "itemId", required = false) UUID itemId,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        requireScope(projectId);
        return stock.movements(warehouseId, projectId, itemId, from, to);
    }

    /** Рухи в CSV / XLSX (ті самі фільтри); lang — мова назв позицій. */
    @GetMapping("/stock/movements/export")
    @PreAuthorize("hasAnyAuthority('warehouse.view', 'warehouse.project')")
    public ResponseEntity<byte[]> exportMovements(
            @RequestParam(name = "format", defaultValue = "xlsx") String format,
            @RequestParam(name = "lang", defaultValue = "uk") String lang,
            @RequestParam(name = "warehouseId", required = false) UUID warehouseId,
            @RequestParam(name = "projectId", required = false) UUID projectId,
            @RequestParam(name = "itemId", required = false) UUID itemId,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        requireScope(projectId);
        return export(stock.movements(warehouseId, projectId, itemId, from, to), format, lang);
    }

    // ---------------------------------------------------------------- портал: давальницькі матеріали

    /** Залишки матеріалів замовника поточного контакту на складах його проєктів і центральному. */
    @GetMapping("/portal/stock/balances")
    @PreAuthorize("hasAuthority('warehouse.view_client')")
    public List<BalanceView> portalBalances() {
        return stock.balances(null, null, null, true);
    }

    @GetMapping("/portal/stock/movements")
    @PreAuthorize("hasAuthority('warehouse.view_client')")
    public List<MovementView> portalMovements(
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return stock.movements(null, null, null, from, to, true);
    }

    @GetMapping("/portal/stock/movements/export")
    @PreAuthorize("hasAuthority('warehouse.view_client')")
    public ResponseEntity<byte[]> portalExport(
            @RequestParam(name = "format", defaultValue = "xlsx") String format,
            @RequestParam(name = "lang", defaultValue = "uk") String lang,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return export(stock.movements(null, null, null, from, to, true), format, lang);
    }

    private static ResponseEntity<byte[]> export(List<MovementView> movements, String format, String lang) {
        if (!"csv".equals(format) && !"xlsx".equals(format)) {
            throw ApiException.validation("format", "invalid_option");
        }
        boolean uk = !"en".equals(lang);
        List<String> header = uk
                ? List.of("Дата", "Склад", "Рух", "Код", "Позиція", "Кількість", "Од.", "Документ", "Коментар", "Проєкт", "Власник",
                "Автор")
                : List.of("Date", "Warehouse", "Movement", "Code", "Item", "Quantity", "Unit", "Document", "Comment", "Project", "Owner",
                "Author");
        List<List<Object>> rows = new ArrayList<>();
        for (MovementView m : movements) {
            String name = m.itemName().getOrDefault(lang, m.itemName().values().stream().findFirst().orElse(m.itemCode()));
            rows.add(List.of(m.happenedOn().toString(), m.warehouseName(), kind(m, uk), m.itemCode(), name, m.quantity(), m.unit(),
                    document(m, uk), m.comment() == null ? "" : m.comment(),
                    m.projectCode() == null ? "" : m.projectCode(),
                    m.ownerName() == null ? (uk ? "Компанія" : "Company") : m.ownerName(),
                    m.createdByName() == null ? "" : m.createdByName()));
        }
        TableExport.File file = TableExport.file(new TableExport.Table(header, rows), format, "safetics-stock-movements",
                uk ? "Рухи" : "Movements");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.name()).build().toString())
                .contentType(MediaType.parseMediaType(file.contentType()))
                .body(file.content());
    }

    @PostMapping("/stock/receipts")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('warehouse.receipt')")
    public List<MovementView> receive(@Valid @RequestBody ReceiptRequest request) {
        requireCentral(request.warehouseId());
        List<MovementView> result = stock.receive(request);
        // Надходження за заявкою: статус заявки — у її задачу
        if (request.requestId() != null) {
            transfers.syncRequestTask(request.requestId());
        }
        return result;
    }

    /** Шаблон надходження: «Позиція» — випадаючий список позицій довідника. */
    @GetMapping("/stock/receipts/template")
    @PreAuthorize("hasAuthority('warehouse.receipt')")
    public ResponseEntity<byte[]> receiptTemplate(@RequestParam(name = "lang", defaultValue = "uk") String lang) {
        return com.safetics.core.export.TableImport.download(stock.receiptTemplate(lang));
    }

    /** Рядки надходження з XLSX / CSV — у форму (нічого не записується). */
    @PostMapping(path = "/stock/receipts/parse", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('warehouse.receipt')")
    public WarehouseDtos.ReceiptFileResult parseReceipt(@RequestParam("file") org.springframework.web.multipart.MultipartFile file) {
        return stock.parseReceipt(com.safetics.core.export.TableImport.read(file));
    }

    @PostMapping("/stock/inventory")
    @PreAuthorize("hasAuthority('warehouse.inventory')")
    public InventoryResult inventory(@Valid @RequestBody InventoryRequest request) {
        requireCentral(request.warehouseId());
        return stock.inventory(request);
    }

    private static String kind(MovementView m, boolean uk) {
        boolean storno = m.reversal();
        return switch (m.kind()) {
            case "receipt" -> uk ? "Надходження" : "Receipt";
            case "report" -> storno ? (uk ? "Сторно рапорту" : "Report reversal") : (uk ? "Витрата з рапорту" : "Report consumption");
            case "task" -> storno ? (uk ? "Сторно задачі" : "Task reversal") : (uk ? "Витрата задачі" : "Task consumption");
            case "transfer_out" -> storno ? (uk ? "Скасоване переміщення" : "Cancelled transfer") : (uk ? "Переміщення: відправлено" : "Transfer sent");
            case "transfer_in" -> uk ? "Переміщення: отримано" : "Transfer received";
            case "install" -> uk ? "Встановлено на обладнання" : "Installed";
            case "uninstall" -> uk ? "Знято з обладнання" : "Removed from equipment";
            case "write_off" -> uk ? "Списання" : "Write-off";
            default -> uk ? "Інвентаризація" : "Inventory";
        };
    }

    private static String document(MovementView m, boolean uk) {
        if (m.shiftId() != null) {
            return (uk ? "Рапорт " : "Report ") + (m.assetCode() == null ? "" : m.assetCode() + " · ") + m.shiftDate()
                    + (m.shiftName() == null ? "" : " " + m.shiftName());
        }
        if (m.transferNumber() != null) {
            return (uk ? "Переміщення №" : "Transfer #") + m.transferNumber();
        }
        if (m.taskNumber() != null) {
            return (uk ? "Задача #" : "Task #") + m.taskNumber() + " " + m.taskTitle();
        }
        String document = m.document() == null ? "" : m.document();
        return m.requestNumber() == null ? document : document + (document.isEmpty() ? "" : " · ") + (uk ? "заявка №" : "request #")
                + m.requestNumber();
    }

    // ---------------------------------------------------------------- доступ

    static boolean has(String authority) {
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> authority.equals(a.getAuthority()));
    }

    /**
     * Дія на центральному складі — лише з «Усі склади й центральний» (warehouse.view); склади проєктів обмежує
     * видимість проєкту (RLS). Невідомий склад — далі сервіс відповість «не знайдено».
     */
    private void requireCentral(UUID warehouseId) {
        if (warehouseId == null || has("warehouse.view")) {
            return;
        }
        boolean central = stock.warehouses(true, null).stream().anyMatch(w -> w.central() && w.id().equals(warehouseId));
        if (central) {
            throw new ApiException(HttpStatus.FORBIDDEN, "central_warehouse", Map.of());
        }
    }

    /** Без «Склад: перегляд» (усі склади) — лише в межах видимого проєкту: projectId обов'язковий. */
    private void requireScope(UUID projectId) {
        if (has("warehouse.view")) {
            return;
        }
        if (projectId == null) {
            throw ApiException.validation("projectId", "required");
        }
        projects.get(projectId);
    }
}
