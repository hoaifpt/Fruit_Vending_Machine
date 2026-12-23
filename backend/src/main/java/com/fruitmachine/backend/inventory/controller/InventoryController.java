package com.fruitmachine.backend.inventory.controller;

import com.fruitmachine.backend.inventory.service.StockMapService;
import com.fruitmachine.backend.common.response.ApiErrorResponse;
import com.fruitmachine.backend.common.response.ApiResponse;
import com.fruitmachine.backend.inventory.dto.*;
import com.fruitmachine.backend.inventory.enums.*;
import com.fruitmachine.backend.inventory.service.InventoryService;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import com.fruitmachine.backend.security.permission.Permissions;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController @RequiredArgsConstructor
@RequestMapping(produces = "application/json")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Inventory", description = "Management of individual physical boxes. ACTIVE ADMIN/STAFF read stock; ADMIN loads directly; Staff or Admin record bowls taken out by hand under an IN_PROGRESS work order (issues #89, #104). No order/payment/reservation/dispense workflows.")
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Invalid parameters, malformed/unknown JSON or validation failure", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid/expired Bearer token or unavailable account", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Authenticated account lacks ADMIN/STAFF role", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Requested item, batch, machine or scoped slot not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server error; no internal details", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
})
public class InventoryController {
    private final InventoryService inventory;
    private final com.fruitmachine.backend.inventory.service.BatchStockService batchStock;
    private final StockMapService stockMaps;
    @PreAuthorize(Permissions.HAS_INVENTORY_LOAD_DIRECT)
    @PostMapping(value = "/api/v1/inventory/load", consumes = "application/json")
    @Operation(operationId = "loadInventory", summary = "Record physically confirmed stock loading",
            description = "INVENTORY_LOAD_DIRECT (ADMIN only since issue #68: Staff loads through a RESTOCK work order, POST /api/v1/work-orders/{id}/restock-lines/{lineId}/loads). Creates N AVAILABLE items and N append-only LOAD rows in one transaction. Product ACTIVE, batch unexpired, Machine ACTIVE/MAINTENANCE and Slot ACTIVE required; the slot must not still hold bowls of another product (409 SLOT_HOLDS_ANOTHER_PRODUCT, DF-04). "
                    + "Physical occupancy includes AVAILABLE/RESERVED/EXPIRED/DISPENSE_FAILED. Total registered batch items include all statuses. "
                    + "Lock order Product/Batch/Machine/Slot serializes state and count checks. Quantity 1..1000 per bounded bulk request, strict JSON integer. "
                    + "Actor is current principal. Operation UUID groups per-item history using reference_id; not an idempotency key. Retries may register more boxes if limits permit. No hardware action.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "N boxes and N per-item history rows registered"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Ineligible product/batch/machine/slot, slot holding another product (SLOT_HOLDS_ANOTHER_PRODUCT), capacity/batch quantity exceeded or database conflict", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<InventoryLoadResponse>> load(@Valid @RequestBody LoadInventoryRequest request) {
        return ResponseEntity.status(201).header("Cache-Control", "no-store").body(ApiResponse.success("Inventory loaded", inventory.loadInventory(request)));
    }
    @PreAuthorize(Permissions.HAS_INVENTORY_REMOVE_EXECUTE)
    @PostMapping(value = "/api/v1/inventory/{id}/remove", consumes = "application/json")
    @Operation(operationId = "removeInventory", summary = "Record a bowl taken out by hand (Staff or Admin, work order)",
            description = "INVENTORY_REMOVE_EXECUTE (Staff or Admin), under an IN_PROGRESS work order of the bowl's machine, by its assignee only "
                    + "(issue #132); the history row keeps who did it (workOrderId missing: 400 WORK_ORDER_REQUIRED; another caller: 403 NOT_ASSIGNEE for another caller who can see the work order (an Administrator reassigns it to themself to take over), 404 for one who cannot; other machine: 409 WORK_ORDER_OTHER_MACHINE; not "
                    + "IN_PROGRESS: 409 WORK_ORDER_NOT_IN_PROGRESS). AVAILABLE, EXPIRED or DISPENSE_FAILED -> REMOVED with removedAt; other states 409. Stock corrections without moving a gate (issue #118). "
                    + "A DISPENSE_FAILED bowl may be handed to the customer of its order instead (handedToCustomer, issue #116): -> SOLD, one SALE history row, order COMPLETED. "
                    + "Locks Slot then Item, preserves last location and original batch quantity. One atomic REMOVE history row stores actor, reason, "
                    + "the reference and before/after status snapshots. No deletion or arbitrary status changes. Issue #93: the bowl must be in an OPEN "
                    + "task of the work order on its slot (409 OPERATION_NOT_IN_TASKS); the task gives the default reason (issue #118; OTHER needs "
                    + "a note), is the history reference and counts the removal. Work orders started before tasks existed keep the free "
                    + "reason and the work order as reference.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Item retained as REMOVED, or SOLD when handed over"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Validation failure or WORK_ORDER_REQUIRED", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Missing INVENTORY_REMOVE_EXECUTE; or (issue #132) 403 NOT_ASSIGNEE: the caller sees the work order but is not its assignee", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Item not found, or work order not found / not visible to the caller", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "WORK_ORDER_OTHER_MACHINE, WORK_ORDER_NOT_IN_PROGRESS, HAND_OVER_NOT_ALLOWED, invalid transition or database conflict", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<InventoryItemResponse>> remove(@PathVariable @Parameter(description = "Inventory item UUID.") UUID id, @Valid @RequestBody RemoveInventoryRequest request) {
        return ok("Inventory removed", inventory.removeInventoryItem(id, request));
    }
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    @GetMapping("/api/v1/inventory")
    @Operation(operationId = "listInventory", summary = "List/filter physical inventory",
            description = "ADMIN or STAFF. Issue #136: Staff (without WORK_ORDER_READ_ALL) reads only machines of their ASSIGNED / ACCEPTED / IN_PROGRESS work orders: another machine (or its item) is 404 (not found), lists without machineId are filtered to those machines (none: empty). Combined exact machine/slot/batch/status filters and optional batch-time expired filter (all statuses). Unknown filter IDs produce empty pages. "
                    + "Database pagination page0/size20/max100 with to-one graph, no collection paging. One approved sort id/status/loadedAt/createdAt/updatedAt, default createdAt,desc plus UUID ascending tie-break. Legacy off-machine rows supported.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Database page of safe item DTOs")
    public ResponseEntity<ApiResponse<InventoryPageResponse>> list(
            @RequestParam(defaultValue = "0") @Min(0) @Parameter(description = "Zero-based page.") int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) @Parameter(description = "Page size 1..100.") int size,
            @RequestParam(required = false) @Parameter(description = "Machine UUID filter.") UUID machineId,
            @RequestParam(required = false) @Parameter(description = "Slot UUID filter.") UUID slotId,
            @RequestParam(required = false) @Parameter(description = "Batch UUID filter.") UUID batchId,
            @RequestParam(required = false) @Parameter(description = "Exact stored inventory status.") InventoryStatus status,
            @RequestParam(required = false) @Parameter(description = "Derived batch expiry <= now when true, > now when false; does not change status.") Boolean expired,
            @RequestParam(defaultValue = "createdAt,desc") @Parameter(description = "One approved field id/status/loadedAt/createdAt/updatedAt, optional asc/desc; asc when omitted.") String sort) {
        return ok("Inventory retrieved", inventory.listInventory(page, size, machineId, slotId, batchId, status, expired, sort));
    }
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    @GetMapping("/api/v1/inventory/{id}")
    @Operation(operationId = "getInventory", summary = "Get physical item details", description = "ADMIN or STAFF. Issue #136: Staff (without WORK_ORDER_READ_ALL) reads only machines of their ASSIGNED / ACCEPTED / IN_PROGRESS work orders: another machine (or its item) is 404 (not found), lists without machineId are filtered to those machines (none: empty). Safe item/batch/product/location DTO, including historical SOLD/REMOVED and legacy off-machine items. UTC expiry and derived expired flag; no recursive entities or credentials.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Inventory item details")
    public ResponseEntity<ApiResponse<InventoryItemResponse>> get(@PathVariable @Parameter(description = "Inventory item UUID.") UUID id) { return ok("Inventory item retrieved", inventory.getInventoryItem(id)); }
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    @GetMapping("/api/v1/machines/{machineId}/inventory")
    @Operation(operationId = "listMachineInventory", summary = "List inventory in a machine", description = "ADMIN or STAFF. Issue #136: Staff (without WORK_ORDER_READ_ALL) reads only machines of their ASSIGNED / ACCEPTED / IN_PROGRESS work orders: another machine (or its item) is 404 (not found), lists without machineId are filtered to those machines (none: empty). Existing machine required. Database page scoped through item slot FK to machine, including retained historical locations. Default createdAt,desc with UUID tie-break.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Machine-scoped inventory page")
    public ResponseEntity<ApiResponse<InventoryPageResponse>> machine(@PathVariable @Parameter(description = "Machine UUID.") UUID machineId,
            @RequestParam(defaultValue = "0") @Min(0) int page, @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @RequestParam(required = false) InventoryStatus status, @RequestParam(required = false) Boolean expired) {
        return ok("Machine inventory retrieved", inventory.getMachineInventory(machineId, page, size, status, expired));
    }
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    @GetMapping("/api/v1/machines/{machineId}/slots/{slotId}/inventory")
    @Operation(operationId = "listSlotInventory", summary = "List inventory in a scoped slot", description = "ADMIN or STAFF. Issue #136: Staff (without WORK_ORDER_READ_ALL) reads only machines of their ASSIGNED / ACCEPTED / IN_PROGRESS work orders: another machine (or its item) is 404 (not found), lists without machineId are filtered to those machines (none: empty). Machine must exist and slot must belong to it; cross-machine slot returns404. Database page including retained historical locations. Default createdAt,desc with UUID tie-break.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Scoped slot inventory page")
    public ResponseEntity<ApiResponse<InventoryPageResponse>> slot(@PathVariable UUID machineId, @PathVariable UUID slotId,
            @RequestParam(defaultValue = "0") @Min(0) int page, @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @RequestParam(required = false) InventoryStatus status, @RequestParam(required = false) Boolean expired) {
        return ok("Slot inventory retrieved", inventory.getSlotInventory(machineId, slotId, page, size, status, expired));
    }
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    @GetMapping("/api/v1/machines/{machineId}/slots/{slotId}/inventory/summary")
    @Operation(operationId = "getSlotInventorySummary", summary = "Get physical/available/sellable slot counts", description = "ADMIN or STAFF. Issue #136: Staff (without WORK_ORDER_READ_ALL) reads only machines of their ASSIGNED / ACCEPTED / IN_PROGRESS work orders: another machine (or its item) is 404 (not found), lists without machineId are filtered to those machines (none: empty). Scoped machine/slot validation. DB aggregates at asOf, no stock counters: occupied includes AVAILABLE/RESERVED/EXPIRED/DISPENSE_FAILED; available requires AVAILABLE+unexpired; sellable additionally ACTIVE product/machine/slot. ExpiredCount includes physically present boxes with past batch expiry or EXPIRED status. Remaining capacity=max(0,capacity-occupied). headStatus/headExpired describe the slot head (bottom bowl, dispensed next: earliest loadedAt, tie-break id); a head that is not AVAILABLE and unexpired blocks the whole column for ordering. Counts and head share one REPEATABLE READ snapshot.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Derived slot stock summary")
    public ResponseEntity<ApiResponse<InventorySummaryResponse>> summary(@PathVariable UUID machineId, @PathVariable UUID slotId) { return ok("Inventory summary retrieved", inventory.getInventorySummary(machineId, slotId)); }
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    @GetMapping("/api/v1/machines/{machineId}/stock-map")
    @Operation(operationId = "getMachineStockMap", summary = "Get the stock of every column of a machine",
            description = "INVENTORY_READ. Issue #136: Staff only for a machine of their ASSIGNED / ACCEPTED / IN_PROGRESS work orders (else 404). Issue #107: one call for the inventory map. Every column (also INACTIVE and empty ones) by slot code, with the "
                    + "state of its gates, the bowls present by status, the sellable count, the head bowl and the products present.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Stock map of the machine"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Machine not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<StockMapResponse>> stockMap(@PathVariable @Parameter(description = "Machine UUID.") UUID machineId) {
        return ok("Stock map retrieved", stockMaps.stockMap(machineId));
    }
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    @GetMapping("/api/v1/inventory/batch-stock")
    @Operation(operationId = "listBatchStock", summary = "Stock per batch", description = "Issue #128. INVENTORY_READ. Per batch: declared, loaded (any status), "
            + "inMachine (AVAILABLE, RESERVED, EXPIRED, DISPENSE_FAILED), sold, removed, remaining = max(0, declared - loaded). Optional productId; stock IN_STOCK "
            + "(not expired, remaining > 0), EXPIRED_IN_STOCK (expired, remaining > 0) or EMPTY (remaining 0); sort expiresAt (default), remaining, batchCode or "
            + "createdAt with asc / desc; other values 400. Paged in the database (page >= 0, size 1 to 100, default 20).")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Batch stock page")
    public ResponseEntity<ApiResponse<com.fruitmachine.backend.inventory.dto.BatchStockPage>> batchStock(
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page index.") int page,
            @RequestParam(defaultValue = "20") @Parameter(description = "Page size, 1 to 100.") int size,
            @RequestParam(required = false) @Parameter(description = "Optional product UUID.") UUID productId,
            @RequestParam(required = false) @Parameter(description = "IN_STOCK, EXPIRED_IN_STOCK or EMPTY.") String stock,
            @RequestParam(required = false) @Parameter(description = "expiresAt (default), remaining, batchCode or createdAt; optional ,asc or ,desc.") String sort) {
        return ok("Batch stock retrieved", batchStock.page(page, size, productId, stock, sort));
    }
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    @GetMapping("/api/v1/inventory/batch-stock/summary")
    @Operation(operationId = "getBatchStockSummary", summary = "Summary of the stock left to load", description = "Issue #128. INVENTORY_READ. batchesInStock and "
            + "boxesInStock (not expired, bowls left to load), boxesExpiringSoon (the part of boxesInStock whose batch expires within 2 days), boxesExpired. Optional productId.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Batch stock summary")
    public ResponseEntity<ApiResponse<com.fruitmachine.backend.inventory.dto.BatchStockSummary>> batchStockSummary(
            @RequestParam(required = false) @Parameter(description = "Optional product UUID.") UUID productId) {
        return ok("Batch stock summary retrieved", batchStock.summary(productId));
    }
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    @GetMapping("/api/v1/inventory/transactions")
    @Operation(operationId = "listInventoryTransactions", summary = "List append-only per-item inventory history", description = "ADMIN or STAFF. Issue #136: Staff (without WORK_ORDER_READ_ALL) reads only machines of their ASSIGNED / ACCEPTED / IN_PROGRESS work orders: another machine (or its item) is 404 (not found), lists without machineId are filtered to those machines (none: empty). DB pagination page0/size20/max100, createdAt,desc with UUID tie-break; optional exact filters; issue #124: stock movements only (LOAD, SALE, EXPIRE, REMOVE, ADJUSTMENT; issue #197: also RETURN with reason JAM_CLEARED, a jammed bowl put back for sale; other returns are never listed; type RESERVE: 400). N loaded boxes produce N LOAD rows sharing referenceId. Snapshot location/actor/status/reason returned, nullable for legacy rows; each row represents one box. No history mutation endpoints.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Inventory history page")
    public ResponseEntity<ApiResponse<InventoryTransactionPageResponse>> transactions(
            @RequestParam(defaultValue = "0") @Min(0) int page, @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @RequestParam(required = false) UUID inventoryItemId, @RequestParam(required = false) UUID machineId,
            @RequestParam(required = false) UUID slotId, @RequestParam(required = false) UUID referenceId,
            @RequestParam(required = false) InventoryTransactionType type) {
        return ok("Inventory transactions retrieved", inventory.listInventoryTransactions(page, size, inventoryItemId, machineId, slotId, referenceId, type));
    }
    private <T> ResponseEntity<ApiResponse<T>> ok(String message, T data) { return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success(message, data)); }
}
