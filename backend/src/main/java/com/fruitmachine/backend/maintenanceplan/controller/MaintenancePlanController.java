package com.fruitmachine.backend.maintenanceplan.controller;

import com.fruitmachine.backend.common.response.ApiErrorResponse;
import com.fruitmachine.backend.common.response.ApiResponse;
import com.fruitmachine.backend.maintenanceplan.dto.*;
import com.fruitmachine.backend.maintenanceplan.service.MaintenancePlanService;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.workorder.dto.WorkOrderResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(value = "/api/v1/maintenance-plans", produces = "application/json")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
@Tag(name = MaintenancePlanController.TAG, description = MaintenancePlanController.TAG_DESCRIPTION)
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Malformed UUID, invalid body, interval/lead, dates or paging", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid/expired Bearer token or unavailable account; kiosk keys are not accepted", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Authenticated account lacks MAINTENANCE_PLAN_READ / MAINTENANCE_PLAN_MANAGE", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server error; no internal details", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
})
public class MaintenancePlanController {
    public static final String TAG = "Maintenance Plans";
    public static final String TAG_DESCRIPTION = "Recurring maintenance per machine: every intervalDays the system creates one MAINTENANCE work order (source SCHEDULE) "
            + "leadDays before the due date, due at dueTime (Asia/Ho_Chi_Minh), assigned to the default assignee or announced to managers, with a copy of the "
            + "plan's checklist template. Finishing it (DONE) moves "
            + "the next due date to completion date + interval; cancelling skips the occurrence. MAINTENANCE_PLAN_READ (ADMIN, STAFF) reads, "
            + "MAINTENANCE_PLAN_MANAGE (ADMIN) changes; every change is audited. Plans are deactivated, never deleted.";

    private final MaintenancePlanService service;
    private final com.fruitmachine.backend.maintenanceplan.service.MaintenancePlanCommands commands;

    @PostMapping(consumes = "application/json")
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_MANAGE)
    @Operation(operationId = "createMaintenancePlan", summary = "Create a maintenance plan",
            description = "MAINTENANCE_PLAN_MANAGE. Machine not INACTIVE (409 MACHINE_INACTIVE); interval 1..365, lead 0..30 and below the interval; firstDueDate today "
                    + "or later (default today + interval); defaultAssigneeId required (400 DEFAULT_ASSIGNEE_REQUIRED), an ACTIVE user with WORK_ORDER_EXECUTE "
                    + "(400 DEFAULT_ASSIGNEE_NOT_VALID). Issue #101: a plan that is due (nextDueDate - leadDays <= today) gets its work order in this request, after the change committed; it is in generatedWorkOrder (null otherwise) and the outcome in lastGenerationNote.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Plan created"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Invalid fields, DEFAULT_ASSIGNEE_REQUIRED or DEFAULT_ASSIGNEE_NOT_VALID", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Machine not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Machine inactive", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<MaintenancePlanResponse>> create(@jakarta.validation.Valid @RequestBody CreateMaintenancePlanRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store").body(ApiResponse.success("Maintenance plan created", commands.create(request)));
    }

    @GetMapping
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_READ)
    @Operation(operationId = "listMaintenancePlans", summary = "List maintenance plans",
            description = "MAINTENANCE_PLAN_READ. Optional machineId and active; by next due date; page >= 0, size 1 to 100 (default 20).")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Page of plans")
    public ResponseEntity<ApiResponse<MaintenancePlanPageResponse>> list(
            @RequestParam(required = false) @Parameter(description = "Optional machine UUID.") UUID machineId,
            @RequestParam(required = false) @Parameter(description = "Optional true / false.") Boolean active,
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page index.") int page,
            @RequestParam(defaultValue = "20") @Parameter(description = "Page size, 1 to 100.") int size) {
        return ok("Maintenance plans retrieved", service.list(machineId, active, page, size));
    }

    @GetMapping("/upcoming")
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_READ)
    @Operation(operationId = "listUpcomingMaintenance", summary = "Upcoming maintenance",
            description = "MAINTENANCE_PLAN_READ. Active plans due within days (1 to 90, default 30; overdue ones included), with their unfinished work orders, by date.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Upcoming plans")
    public ResponseEntity<ApiResponse<List<MaintenancePlanResponse>>> upcoming(
            @RequestParam(defaultValue = "30") @Parameter(description = "Days ahead, 1 to 90.") int days,
            @RequestParam(required = false) @Parameter(description = "Optional machine UUID.") UUID machineId) {
        return ok("Upcoming maintenance retrieved", service.upcoming(days, machineId));
    }

    @GetMapping("/{id}")
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_READ)
    @Operation(operationId = "getMaintenancePlan", summary = "Get one maintenance plan", description = "MAINTENANCE_PLAN_READ.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Found"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Plan not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<MaintenancePlanResponse>> get(@PathVariable @Parameter(description = "Plan UUID.") UUID id) {
        return ok("Maintenance plan retrieved", service.get(id));
    }

    @GetMapping("/{id}/work-orders")
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_READ)
    @Operation(operationId = "listMaintenancePlanWorkOrders", summary = "Work orders of a plan", description = "MAINTENANCE_PLAN_READ. Issue #107: paginated, default page 0, size 20 (maximum 100), scheduledFor,desc (newest occurrence first).")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Found"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Plan not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<PlanWorkOrderPageResponse>> workOrders(@PathVariable @Parameter(description = "Plan UUID.") UUID id,
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page index.") int page,
            @RequestParam(defaultValue = "20") @Parameter(description = "Page size, 1 to 100.") int size,
            @RequestParam(defaultValue = "scheduledFor,desc") @Parameter(description = "One approved field: scheduledFor, dueAt, createdAt, status; optional asc/desc, asc when omitted.") String sort) {
        return ok("Maintenance plan work orders retrieved", service.workOrders(id, page, size, sort));
    }

    @PatchMapping(value = "/{id}", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_MANAGE)
    @Operation(operationId = "updateMaintenancePlan", summary = "Change a maintenance plan",
            description = "MAINTENANCE_PLAN_MANAGE. Partial; version required (stale 409 STALE_VERSION). nextDueDate today or later; changing intervalDays does not "
                    + "move nextDueDate. No change: 200 without an audit row. The default assignee can be changed (400 DEFAULT_ASSIGNEE_NOT_VALID, which "
                    + "includes MAINTENANCE_COMMAND_EXECUTE when the plan has tasks), not cleared (400 DEFAULT_ASSIGNEE_REQUIRED). Generation runs when "
                    + "nextDueDate, leadDays or the default assignee changed. Issue #101: a plan that is due (nextDueDate - leadDays <= today) gets its work order in this request, after the change committed; it is in generatedWorkOrder (null otherwise) and the outcome in lastGenerationNote.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Plan after the change"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Invalid fields, DEFAULT_ASSIGNEE_REQUIRED or DEFAULT_ASSIGNEE_NOT_VALID", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Plan not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Stale version", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<MaintenancePlanResponse>> update(@PathVariable @Parameter(description = "Plan UUID.") UUID id,
            @jakarta.validation.Valid @RequestBody UpdateMaintenancePlanRequest request) {
        return ok("Maintenance plan updated", commands.update(id, request));
    }

    @PutMapping(value = "/{id}/checklist", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_MANAGE)
    @Operation(operationId = "replaceMaintenancePlanChecklist", summary = "Set the checklist template of a plan",
            description = "MAINTENANCE_PLAN_MANAGE. Issue #82: replaces the whole template, 0..30 items in order (label, required default true, photoRequired "
                    + "default false). Every work order the plan generates from now on starts with a copy; work orders already generated keep theirs. "
                    + "Audited (MAINTENANCE_PLAN_CHECKLIST_UPDATED) when it changes.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Plan with its checklist"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Plan not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<MaintenancePlanResponse>> replaceChecklist(@PathVariable @Parameter(description = "Plan UUID.") UUID id,
            @RequestBody com.fruitmachine.backend.workorder.evidence.dto.ReplacePlanChecklistRequest request) {
        return ok("Maintenance plan checklist updated", service.replaceChecklist(id, request));
    }

    @PutMapping(value = "/{id}/tasks", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_MANAGE)
    @Operation(operationId = "replaceMaintenancePlanTasks", summary = "Set the task templates of a plan",
            description = "MAINTENANCE_PLAN_MANAGE. Issue #93: replaces the whole list, 0..20 templates (slot of the plan's machine, type, optional "
                    + "instructions; one per slot and type, else 400). Every work order the plan generates from now on starts with these tasks "
                    + "(and goes unassigned when the default assignee cannot operate machine columns); work orders already generated keep theirs. "
                    + "Audited (MAINTENANCE_PLAN_TASKS_UPDATED) when they change. Issue #101: tasks need a default assignee holding "
                    + "MAINTENANCE_COMMAND_EXECUTE (400 DEFAULT_ASSIGNEE_NOT_VALID).")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Plan with its task templates"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Invalid tasks or DEFAULT_ASSIGNEE_NOT_VALID", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Plan not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<MaintenancePlanResponse>> replaceTasks(@PathVariable @Parameter(description = "Plan UUID.") UUID id,
            @RequestBody com.fruitmachine.backend.workorder.task.dto.ReplacePlanTasksRequest request) {
        return ok("Maintenance plan tasks updated", service.replaceTasks(id, request));
    }

    @PostMapping("/{id}/activate")
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_MANAGE)
    @Operation(operationId = "activateMaintenancePlan", summary = "Activate a plan", description = "MAINTENANCE_PLAN_MANAGE. Idempotent. Issue #101: a plan that is due (nextDueDate - leadDays <= today) gets its work order in this request, after the change committed; it is in generatedWorkOrder (null otherwise) and the outcome in lastGenerationNote.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Plan after the change"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Plan not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Stale version", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<MaintenancePlanResponse>> activate(@PathVariable @Parameter(description = "Plan UUID.") UUID id) {
        return ok("Maintenance plan activated", commands.setActive(id, true));
    }

    @PostMapping("/{id}/deactivate")
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_MANAGE)
    @Operation(operationId = "deactivateMaintenancePlan", summary = "Deactivate a plan",
            description = "MAINTENANCE_PLAN_MANAGE. Idempotent. No new work orders; existing ones stay linked (plans are never deleted).")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Plan after the change"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Plan not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Stale version", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<MaintenancePlanResponse>> deactivate(@PathVariable @Parameter(description = "Plan UUID.") UUID id) {
        return ok("Maintenance plan deactivated", commands.setActive(id, false));
    }

    @PostMapping("/{id}/generate-now")
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_MANAGE)
    @Operation(operationId = "generateMaintenancePlanWorkOrder", summary = "Create the plan's work order now",
            description = "MAINTENANCE_PLAN_MANAGE. The current occurrence regardless of lead days. 409 MAINTENANCE_PLAN_INACTIVE, PLAN_HAS_OPEN_WORK_ORDER, "
                    + "OCCURRENCE_ALREADY_GENERATED (a work order of the occurrence that is not CANCELLED) or MACHINE_INACTIVE. Issue #134: an occurrence "
                    + "whose work order was cancelled (lastGenerationNote OCCURRENCE_CANCELLED) is generated again, for the same scheduledFor.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Work order created"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Plan not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Plan inactive, unfinished work order, occurrence generated or machine inactive", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderResponse>> generateNow(@PathVariable @Parameter(description = "Plan UUID.") UUID id) {
        return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store").body(ApiResponse.success("Work order created", service.generateNow(id)));
    }

    private static <T> ResponseEntity<ApiResponse<T>> ok(String message, T data) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success(message, data));
    }
}
