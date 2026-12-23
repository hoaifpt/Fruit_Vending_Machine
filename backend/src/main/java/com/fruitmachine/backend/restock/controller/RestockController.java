package com.fruitmachine.backend.restock.controller;

import com.fruitmachine.backend.common.response.ApiErrorResponse;
import com.fruitmachine.backend.common.response.ApiResponse;
import com.fruitmachine.backend.restock.dto.*;
import com.fruitmachine.backend.restock.service.RestockExecutionService;
import com.fruitmachine.backend.restock.service.RestockPlanningService;
import com.fruitmachine.backend.restock.service.RestockSuggestionService;
import com.fruitmachine.backend.restock.service.RestockViewService;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.workorder.dto.RestockLineInput;
import com.fruitmachine.backend.workorder.dto.WorkOrderResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(produces = "application/json")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
@Tag(name = RestockController.TAG, description = RestockController.TAG_DESCRIPTION)
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Malformed UUID or body, slot of another machine, quantity above capacity, not a RESTOCK work order", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid/expired Bearer token or unavailable account; kiosk keys are not accepted", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Authenticated account lacks RESTOCK_PLAN / RESTOCK_EXECUTE / WORK_ORDER_READ_ASSIGNED; or (issue #132) 403 NOT_ASSIGNEE: the caller sees the work order but is not its assignee", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server error; no internal details", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
})
public class RestockController {
    public static final String TAG = "Restock";
    public static final String TAG_DESCRIPTION = "Restock workflow on RESTOCK work orders: Admin (RESTOCK_PLAN) gets per-slot suggestions and plans lines; the assignee "
            + "(RESTOCK_EXECUTE) loads bowls against a line of the IN_PROGRESS work order (history references the line); completion compares planned and "
            + "loaded. Direct POST /api/v1/inventory/load is ADMIN only. 409 messages start with a code: RESTOCK_WITHOUT_LINES, LINE_ALREADY_LOADED, "
            + "DUPLICATE_LINE, SLOT_INACTIVE, PRODUCT_INACTIVE, NOTHING_TO_RESTOCK, WORK_ORDER_NOT_IN_PROGRESS, BATCH_PRODUCT_MISMATCH, BATCH_EXPIRED, "
            + "EXPIRY_INVERSION, SLOT_HOLDS_ANOTHER_PRODUCT, SLOT_CAPACITY_EXCEEDED, BATCH_QUANTITY_EXCEEDED, RESTOCK_VARIANCE_REASON_REQUIRED, BATCH_NOT_LINE_BATCH, BATCH_REQUIRED, BATCH_SALE_BLOCKED, "
            + "REMOVAL_RESULT_REQUIRED. Issue #130: a column that must be emptied first (the suggestion EMPTY_THEN_LOAD) always has its removal task: "
            + "an EMPTY_COLUMN task (system, \"Xả ngăn trước khi nạp\") is added with the line and again at check-in when it has none.";

    private final RestockSuggestionService suggestions;
    private final RestockPlanningService planning;
    private final RestockExecutionService execution;
    private final RestockViewService views;

    @GetMapping("/api/v1/machines/{machineId}/restock-suggestions")
    @PreAuthorize(Permissions.HAS_RESTOCK_PLAN)
    @Operation(operationId = "getRestockSuggestions", summary = "Restock suggestions of a machine",
            description = "RESTOCK_PLAN. Per slot: counts, head status, current product, open alerts and NONE / LOAD / EMPTY_THEN_LOAD with a load quantity. "
                    + "One aggregate query; nothing is locked.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Suggestions"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Machine not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<RestockSuggestionResponse>> suggestions(@PathVariable @Parameter(description = "Machine UUID.") UUID machineId) {
        return ok("Restock suggestions retrieved", suggestions.suggestions(machineId));
    }

    @PostMapping(value = "/api/v1/machines/{machineId}/restock-work-orders", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_RESTOCK_PLAN)
    @Operation(operationId = "createRestockWorkOrderFromSuggestions", summary = "Create a RESTOCK work order from suggestions",
            description = "RESTOCK_PLAN (with WORK_ORDER_MANAGE). Lines for every slot whose suggestion is not NONE and whose product is known; open stock alerts "
                    + "of those slots linked. Nothing to restock: 409 NOTHING_TO_RESTOCK.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Work order created"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Machine not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Nothing to restock or machine inactive", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderResponse>> fromSuggestions(@PathVariable @Parameter(description = "Machine UUID.") UUID machineId,
            @RequestBody CreateRestockWorkOrderRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store")
                .body(ApiResponse.success("Restock work order created", planning.createFromSuggestions(machineId, request)));
    }

    @PostMapping(value = "/api/v1/work-orders/{id}/restock-lines", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_RESTOCK_PLAN)
    @Operation(operationId = "addRestockLine", summary = "Add a restock line", description = "RESTOCK_PLAN. RESTOCK work order not DONE / CANCELLED. "
            + "Issue #130: a column that must be emptied (expired, failed, expiring-today, off-sale or blocking head bowls) gets its EMPTY_COLUMN task "
            + "(system) unless the work order has an OPEN or DONE EMPTY_COLUMN / REMOVE_EXPIRED / REMOVE_DAMAGED task on it; it may then be planned up to its "
            + "capacity. Any other column only up to its free space (capacity minus the bowls in it now): 400 with fieldErrors.plannedQuantity."
            + " Issue #193: one product per column: 409 SLOT_HOLDS_ANOTHER_PRODUCT (params.slotCode, params.products) while the "
            + "column holds bowls of another product and this work order has no OPEN or DONE EMPTY_COLUMN task for it (emptyColumn: "
            + "true adds one; REMOVE_EXPIRED / REMOVE_DAMAGED do not count); 409 SLOT_PLANNED_FOR_ANOTHER_PRODUCT (params.slotCode, "
            + "params.product) when another line of the work order plans another product for it.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Line after the change"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order, line, slot or product not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Finished work order, line already loaded, duplicate line, inactive slot or product, SLOT_HOLDS_ANOTHER_PRODUCT, SLOT_PLANNED_FOR_ANOTHER_PRODUCT", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<RestockLineResponse>> addLine(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @RequestBody RestockLineInput request) {
        return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store").body(ApiResponse.success("Restock line added", planning.addLine(id, request)));
    }

    @PatchMapping(value = "/api/v1/work-orders/{id}/restock-lines/{lineId}", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_RESTOCK_PLAN)
    @Operation(operationId = "updateRestockLine", summary = "Change a restock line", description = "RESTOCK_PLAN. Only while nothing was loaded against it (409 LINE_ALREADY_LOADED). "
            + "Issue #130: a new plannedQuantity follows the rule of adding a line (the column's removal task is added when needed; else 400 "
            + "fieldErrors.plannedQuantity above the free space)."
            + " Issue #193: a new productId or plannedQuantity also follows its one-product-per-column rule (409 "
            + "SLOT_HOLDS_ANOTHER_PRODUCT, SLOT_PLANNED_FOR_ANOTHER_PRODUCT).")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Line after the change"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order, line, slot or product not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Finished work order, line already loaded, duplicate line, inactive slot or product, SLOT_HOLDS_ANOTHER_PRODUCT, SLOT_PLANNED_FOR_ANOTHER_PRODUCT", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<RestockLineResponse>> updateLine(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @PathVariable @Parameter(description = "Line UUID.") UUID lineId, @RequestBody UpdateRestockLineRequest request) {
        return ok("Restock line updated", planning.updateLine(id, lineId, request));
    }

    @DeleteMapping("/api/v1/work-orders/{id}/restock-lines/{lineId}")
    @PreAuthorize(Permissions.HAS_RESTOCK_PLAN)
    @Operation(operationId = "deleteRestockLine", summary = "Delete a restock line", description = "RESTOCK_PLAN. Only while nothing was loaded against it.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Line after the change"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order, line, slot or product not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Finished work order, line already loaded, duplicate line, inactive slot or product", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<Void>> deleteLine(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @PathVariable @Parameter(description = "Line UUID.") UUID lineId) {
        planning.deleteLine(id, lineId);
        return ok("Restock line deleted", null);
    }

    @PostMapping(value = "/api/v1/work-orders/{id}/restock-lines/{lineId}/loads", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_RESTOCK_EXECUTE)
    @Operation(operationId = "loadRestockLine", summary = "Load bowls against a restock line",
            description = "Issue #128: the line's batch is loaded: the chosen one (another batchId: 409 BATCH_NOT_LINE_BATCH; none sent: the chosen one), else the "
                    + "batch sent, else the FEFO default (none: 409 BATCH_REQUIRED). May be called many times (adds up). "
                    + "RESTOCK_EXECUTE, the assignee (issue #132; another caller: 403 NOT_ASSIGNEE or 404) of the IN_PROGRESS RESTOCK work order. Batch of the line's product, valid beyond the reservation "
                    + "hold; slot ACTIVE or ERROR; capacity and the batch's declared quantity; a batch expiring earlier than bowls already in the column is "
                    + "409 EXPIRY_INVERSION unless acknowledged. Issue #130: while the column's removal task (EMPTY_COLUMN, REMOVE_EXPIRED or REMOVE_DAMAGED) "
                    + "is OPEN: 409 REMOVAL_RESULT_REQUIRED with fieldErrors.taskId (before the capacity check); record its result first. Creates AVAILABLE bowls with strictly increasing loaded_at and LOAD history referencing the line.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Bowls loaded"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order, line or batch not found, or work order of someone else", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "A loading rule does not hold (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<RestockLoadResponse>> load(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @PathVariable @Parameter(description = "Line UUID.") UUID lineId, @RequestBody RestockLoadRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store").body(ApiResponse.success("Bowls loaded", execution.load(id, lineId, request)));
    }

    @GetMapping("/api/v1/work-orders/{id}/restock")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_READ_ASSIGNED)
    @Operation(operationId = "getRestock", summary = "Restock view of a work order",
            description = "WORK_ORDER_READ_ASSIGNED, same visibility as the work order. Lines with loads, linked maintenance commands and removed bowls by reason.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Restock view"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order not found or not RESTOCK", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<RestockViewResponse>> view(@PathVariable @Parameter(description = "Work order UUID.") UUID id) {
        return ok("Restock retrieved", views.view(id));
    }

    private static <T> ResponseEntity<ApiResponse<T>> ok(String message, T data) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success(message, data));
    }
}
