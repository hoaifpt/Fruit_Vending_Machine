package com.fruitmachine.backend.workorder.controller;

import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.bind.annotation.RequestPart;
import com.fruitmachine.backend.workorder.evidence.service.WorkLogService;
import com.fruitmachine.backend.workorder.evidence.service.CheckInOutService;
import com.fruitmachine.backend.workorder.evidence.dto.WorkLogResponse;
import com.fruitmachine.backend.workorder.dto.DeclineWorkOrderRequest;
import com.fruitmachine.backend.common.response.ApiErrorResponse;
import com.fruitmachine.backend.common.response.ApiResponse;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.workorder.dto.*;
import com.fruitmachine.backend.workorder.enums.WorkOrderPriority;
import com.fruitmachine.backend.workorder.enums.WorkOrderSource;
import com.fruitmachine.backend.workorder.enums.WorkOrderStatus;
import com.fruitmachine.backend.workorder.enums.WorkOrderType;
import com.fruitmachine.backend.workorder.service.WorkOrderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.List;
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
@Tag(name = WorkOrderController.TAG, description = WorkOrderController.TAG_DESCRIPTION)
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Malformed UUID, invalid filter, paging or body", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid/expired Bearer token or unavailable account; kiosk keys are not accepted", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Authenticated account lacks the WORK_ORDER_* permission of the operation; or (issue #132) 403 NOT_ASSIGNEE: the caller sees the work order but is not its assignee", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server error; no internal details", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
})
public class WorkOrderController {
    public static final String TAG = "Work Orders";
    public static final String TAG_DESCRIPTION = "Jobs done at a machine: RESTOCK, MAINTENANCE, INCIDENT. Admin (WORK_ORDER_MANAGE) creates, edits, assigns, cancels, or "
            + "takes the work themself (selfAssign). Issue #132: only the assignee (WORK_ORDER_EXECUTE, Staff or Admin) executes: accepts or declines, checks in at the machine with a photo, "
            + "works, and checks out with a photo (issue #109, no review). OPEN -> ASSIGNED -> ACCEPTED -> IN_PROGRESS -> DONE, CANCELLED before DONE. The check-in "
            + "puts the machine in MAINTENANCE; the last check-out puts it back to ACTIVE. Without WORK_ORDER_READ_ALL, work orders assigned to others are 404. "
            + "A caller who can see a work order but is not its assignee gets 403 NOT_ASSIGNEE for the work itself; an Administrator takes over by "
            + "reassigning it to themself (POST …/assign, IN_PROGRESS kept). Notes, assign, cancel, edit and the checklist before check-in stay management actions. "
            + "409 messages start with a code: INVALID_WORK_ORDER_TRANSITION, STALE_VERSION, MACHINE_INACTIVE, MACHINE_HAS_ACTIVE_ORDERS, "
            + "MACHINE_COMMAND_IN_PROGRESS, ALERT_ALREADY_HANDLED, ALERT_RESOLVED, WORK_ORDER_NOT_IN_PROGRESS, WORK_ORDER_NOT_FINISHED, EVIDENCE_INCOMPLETE, "
            + "EVIDENCE_LIMIT_REACHED, CHECK_PHOTO_KEPT, COLUMN_OPEN, STOP_MACHINE_REQUIRED, HEAD_NOT_READY, TASKS_INCOMPLETE, RESTOCK_VARIANCE_REASON_REQUIRED.";

    private final WorkOrderService service;
    private final CheckInOutService checkInOut;
    private final WorkLogService workLogs;

    @PostMapping(value = "/api/v1/work-orders", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    @Operation(operationId = "createWorkOrder", summary = "Create a work order",
            description = "WORK_ORDER_MANAGE. Source MANUAL; OPEN without assignee, ASSIGNED (assignee notified) with one, ACCEPTED by the caller with selfAssign. Machine must exist and not be "
                    + "INACTIVE (409 MACHINE_INACTIVE); dueAt not in the past."
                    + " Restock lines follow the rules of POST /work-orders/{id}/restock-lines; an EMPTY_COLUMN task sent in tasks counts (issue #193).")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Work order created"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Machine not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Machine inactive, or a restock line refused (SLOT_HOLDS_ANOTHER_PRODUCT, SLOT_PLANNED_FOR_ANOTHER_PRODUCT, DUPLICATE_LINE, ...)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderResponse>> create(@RequestBody CreateWorkOrderRequest request) {
        return created("Work order created", service.create(request));
    }

    @PostMapping(value = "/api/v1/alerts/{alertId}/work-orders", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    @Operation(operationId = "createWorkOrderFromAlert", summary = "Create a work order for an alert",
            description = "WORK_ORDER_MANAGE. Source ALERT, the alert's machine, linked to the alert; an OPEN alert becomes ACKNOWLEDGED. Defaults come "
                    + "from the alert (type: RESTOCK for stock / expiry alerts, INCIDENT for machine faults since issue #158, else MAINTENANCE; default "
                    + "column tasks of the alert's slot). A RESOLVED alert is 409 ALERT_RESOLVED; an alert already handled by an unfinished work order is 409 ALERT_ALREADY_HANDLED "
                    + "(the message names that work order). selfAssign: ACCEPTED by the caller. Body optional.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Work order created"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Alert not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Alert resolved or already handled", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderResponse>> createFromAlert(@PathVariable @Parameter(description = "Alert UUID.") UUID alertId,
            @RequestBody(required = false) CreateWorkOrderFromAlertRequest request) {
        return created("Work order created", service.createFromAlert(alertId, request));
    }

    @GetMapping("/api/v1/work-orders")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_READ_ALL)
    @Operation(operationId = "listWorkOrders", summary = "List work orders",
            description = "WORK_ORDER_READ_ALL. Filters: status (repeatable), type, source, machineId, assigneeId, priority, overdue=true, createdAt range "
                    + "(from inclusive, to exclusive). Sorted URGENT, HIGH, NORMAL, LOW, then due time (none last), then oldest; page >= 0, size 1 to 100 (default 20).")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Page of work orders")
    public ResponseEntity<ApiResponse<WorkOrderPageResponse>> list(
            @RequestParam(required = false) @Parameter(description = "Optional statuses (repeat the parameter); default all.") List<WorkOrderStatus> status,
            @RequestParam(required = false) @Parameter(description = "Optional type.") WorkOrderType type,
            @RequestParam(required = false) @Parameter(description = "Optional source.") WorkOrderSource source,
            @RequestParam(required = false) @Parameter(description = "Optional machine UUID.") UUID machineId,
            @RequestParam(required = false) @Parameter(description = "Optional assignee UUID.") UUID assigneeId,
            @RequestParam(required = false) @Parameter(description = "Optional priority.") WorkOrderPriority priority,
            @RequestParam(defaultValue = "false") @Parameter(description = "true: only unfinished work orders past their due time.") boolean overdue,
            @RequestParam(required = false) @Parameter(description = "Optional start of createdAt, inclusive, ISO-8601.") Instant from,
            @RequestParam(required = false) @Parameter(description = "Optional end of createdAt, exclusive, ISO-8601; after from.") Instant to,
            @RequestParam(required = false) @Parameter(description = "Issue #70: optional maintenance plan UUID (SCHEDULE work orders of that plan).") UUID maintenancePlanId,
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page index.") int page,
            @RequestParam(defaultValue = "20") @Parameter(description = "Page size, 1 to 100.") int size) {
        return ok("Work orders retrieved", service.list(status, type, source, machineId, assigneeId, priority, overdue, from, to, maintenancePlanId, page, size));
    }

    @GetMapping("/api/v1/work-orders/me")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_READ_ASSIGNED)
    @Operation(operationId = "listMyWorkOrders", summary = "List my work orders",
            description = "WORK_ORDER_READ_ASSIGNED. Work orders assigned to the caller; optional status (repeatable) and overdue; same order and paging as the full list.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Page of work orders")
    public ResponseEntity<ApiResponse<WorkOrderPageResponse>> mine(
            @RequestParam(required = false) @Parameter(description = "Optional statuses (repeat the parameter); default all.") List<WorkOrderStatus> status,
            @RequestParam(defaultValue = "false") @Parameter(description = "true: only unfinished work orders past their due time.") boolean overdue,
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page index.") int page,
            @RequestParam(defaultValue = "20") @Parameter(description = "Page size, 1 to 100.") int size) {
        return ok("Work orders retrieved", service.mine(status, overdue, page, size));
    }

    @GetMapping("/api/v1/work-orders/{id}")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_READ_ASSIGNED)
    @Operation(operationId = "getWorkOrder", summary = "Get one work order",
            description = "WORK_ORDER_READ_ASSIGNED; without WORK_ORDER_READ_ALL only the caller's own work orders (others are 404). Includes linked alerts and version.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Work order"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderResponse>> get(@PathVariable @Parameter(description = "Work order UUID.") UUID id) {
        return ok("Work order retrieved", service.get(id));
    }

    @GetMapping("/api/v1/work-orders/{id}/events")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_READ_ASSIGNED)
    @Operation(operationId = "listWorkOrderEvents", summary = "Work order history", description = "Same visibility as the detail. Append-only. Issue #107: paginated, default page 0, size 20 (maximum 100), createdAt,asc.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "History page"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderEventPageResponse>> events(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page index.") int page,
            @RequestParam(defaultValue = "20") @Parameter(description = "Page size, 1 to 100.") int size,
            @RequestParam(defaultValue = "createdAt,asc") @Parameter(description = "One approved field: createdAt, type; optional asc/desc, asc when omitted.") String sort) {
        return ok("Work order history retrieved", service.events(id, page, size, sort));
    }

    @PatchMapping(value = "/api/v1/work-orders/{id}", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    @Operation(operationId = "updateWorkOrder", summary = "Edit a work order",
            description = "WORK_ORDER_MANAGE. title, description, priority, dueAt of an unfinished work order; stale version 409 STALE_VERSION. No change: 200 without history.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Work order after the action"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order (or linked alert) not found, or assigned to someone else", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Invalid transition, stale version or machine precondition (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderResponse>> update(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @RequestBody UpdateWorkOrderRequest request) {
        return ok("Work order updated", service.update(id, request));
    }

    @PostMapping(value = "/api/v1/work-orders/{id}/assign", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    @Operation(operationId = "assignWorkOrder", summary = "Assign or reassign",
            description = "WORK_ORDER_MANAGE. OPEN, ASSIGNED and ACCEPTED -> ASSIGNED (the new assignee accepts again); IN_PROGRESS keeps its status. The new "
                    + "and the previous assignee are notified. Issue #197: linked OPEN alerts become ACKNOWLEDGED by the caller.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Work order after the action"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order (or linked alert) not found, or assigned to someone else", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Invalid transition, stale version or machine precondition (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderResponse>> assign(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @RequestBody AssignWorkOrderRequest request) {
        return ok("Work order assigned", service.assign(id, request));
    }

    @PostMapping(value = "/api/v1/work-orders/{id}/unassign", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    @Operation(operationId = "unassignWorkOrder", summary = "Unassign", description = "WORK_ORDER_MANAGE. ASSIGNED or ACCEPTED -> OPEN.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Work order after the action"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order (or linked alert) not found, or assigned to someone else", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Invalid transition, stale version or machine precondition (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderResponse>> unassign(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @RequestBody VersionRequest request) {
        return ok("Work order unassigned", service.unassign(id, request));
    }

    @PostMapping(value = "/api/v1/work-orders/{id}/accept")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    @Operation(operationId = "acceptWorkOrder", summary = "Accept a work order",
            description = "WORK_ORDER_EXECUTE, the assignee. Issue #109: ASSIGNED -> ACCEPTED; again: 200 unchanged. The creator is notified. Issue #124: optional "
                    + "JSON body {version}; a stale version is 409 STALE_VERSION.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Work order after the action"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order not found, or not visible to the caller (one who can see it but is not its assignee: 403 NOT_ASSIGNEE)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Invalid transition or precondition (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderResponse>> accept(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @RequestBody(required = false) com.fruitmachine.backend.workorder.dto.AcceptWorkOrderRequest request) {
        return ok("Work order accepted", service.accept(id, request == null ? null : request.version()));
    }

    @PostMapping(value = "/api/v1/work-orders/{id}/decline", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    @Operation(operationId = "declineWorkOrder", summary = "Decline a work order",
            description = "WORK_ORDER_EXECUTE, the assignee. Issue #109: ASSIGNED or ACCEPTED -> OPEN without assignee, with a reason; the WORK_ORDER_MANAGE holders are "
                    + "notified. Not after the check-in (409).")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Work order after the action"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order not found, or not visible to the caller (one who can see it but is not its assignee: 403 NOT_ASSIGNEE)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Invalid transition or precondition (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderResponse>> decline(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @RequestBody DeclineWorkOrderRequest request) {
        return ok("Work order declined", service.decline(id, request));
    }

    @PostMapping(value = "/api/v1/work-orders/{id}/check-in", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    @Operation(operationId = "checkInWorkOrder", summary = "Check in at the machine",
            description = "WORK_ORDER_EXECUTE, the assignee. Issue #109: ACCEPTED -> IN_PROGRESS. multipart/form-data: `photo` (required, JPEG or PNG by content, at most "
                    + "10 MB; missing: 400 CHECK_IN_PHOTO_REQUIRED), optional `note` (at most 500 characters), `version` (stale: 409 STALE_VERSION) and, issue #124, `stopMachine` (default true; only an INCIDENT may "
                    + "keep its machine selling, 409 STOP_MACHINE_REQUIRED when it has column tasks). An ACTIVE machine that is stopped goes to MAINTENANCE: 409 "
                    + "MACHINE_HAS_ACTIVE_ORDERS / MACHINE_COMMAND_IN_PROGRESS while customers are served; an INACTIVE machine is 409 MACHINE_INACTIVE; a RESTOCK without "
                    + "lines is 409 RESTOCK_WITHOUT_LINES. On any error nothing changes.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Work order after the action"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order not found, or not visible to the caller (one who can see it but is not its assignee: 403 NOT_ASSIGNEE)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Invalid transition or precondition (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderResponse>> checkIn(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @RequestPart(name = "photo", required = false) @Parameter(description = "The photo taken at the machine (required).") MultipartFile photo,
            @RequestParam(required = false) @Parameter(description = "Optional note, at most 500 characters.") String note,
            @RequestParam(required = false) @Parameter(description = "Optional: the version last read.") Long version,
            @RequestParam(required = false) @Parameter(description = "Issue #124, INCIDENT only: false keeps an ACTIVE machine selling. Default true.") Boolean stopMachine) {
        return ok("Checked in", checkInOut.checkIn(id, photo, note, version, stopMachine));
    }

    @PostMapping(value = "/api/v1/work-orders/{id}/check-out", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    @Operation(operationId = "checkOutWorkOrder", summary = "Check out and finish the work order",
            description = "WORK_ORDER_EXECUTE, the assignee. Issue #109: IN_PROGRESS -> DONE at once. multipart/form-data (issue #124): `photos` (1 to 5 JPEG or PNG, "
                    + "each at most 10 MB; none: 400 CHECK_OUT_PHOTO_REQUIRED; they count toward the photos of the work order, 409 EVIDENCE_LIMIT_REACHED), `note` "
                    + "(required, at most 2000 characters), optional `version` (stale: 409 STALE_VERSION), `resolveLinkedAlerts` (default true; false keeps them open) "
                    + "and `lineVariances` (a JSON string [{lineId, reason}] for RESTOCK lines loaded differently than planned). The response carries machineStatus. "
                    + "409 COLUMN_OPEN while a gate of the machine is open and / or HEAD_NOT_READY while a column has bowls but none in the selling position (issue #118; both as keys of fieldErrors), MACHINE_COMMAND_IN_PROGRESS while a maintenance command runs, "
                    + "TASKS_INCOMPLETE, RESTOCK_VARIANCE_REASON_REQUIRED, EVIDENCE_INCOMPLETE. Issue #170, the same for RESTOCK, MAINTENANCE and INCIDENT: "
                    + "an OPEN column task: 409 TASKS_INCOMPLETE with params.tasks [{taskId, slotCode, type, remaining}]; a gate open: 409 COLUMN_OPEN; an empty "
                    + "selling position: 409 HEAD_NOT_READY with params.slotCodes; a required checklist item unchecked or its required photo missing (any work order "
                    + "with checklist items, whatever its source): 409 EVIDENCE_INCOMPLETE with fieldErrors {field checklist, code CHECKLIST_INCOMPLETE or "
                    + "CHECKLIST_PHOTO_REQUIRED, params.items: the labels}; no checklist: no evidence check. Effects: linked alerts resolved, the machine back to ACTIVE unless another work order of it is "
                    + "IN_PROGRESS, RESTOCK health check, maintenance plan next due date; the creator and the managers are notified.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Work order after the action"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order not found, or not visible to the caller (one who can see it but is not its assignee: 403 NOT_ASSIGNEE)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Invalid transition or precondition (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderResponse>> checkOut(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @RequestPart(name = "photos", required = false) @Parameter(description = "Photos taken after the work, 1 to 5.") List<MultipartFile> photos,
            @RequestParam(required = false) @Parameter(description = "What was done (required), at most 2000 characters.") String note,
            @RequestParam(required = false) @Parameter(description = "Optional: the version last read.") Long version,
            @RequestParam(required = false) @Parameter(description = "Default true: the linked alerts are resolved.") Boolean resolveLinkedAlerts,
            @RequestParam(required = false) @Parameter(description = "RESTOCK: JSON array [{\"lineId\": \"…\", \"reason\": \"…\"}].") String lineVariances) {
        return ok("Work order completed", checkInOut.checkOut(id, photos, note, version, resolveLinkedAlerts, lineVariances));
    }

    @GetMapping("/api/v1/work-orders/{id}/work-log")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_READ_ASSIGNED)
    @Operation(operationId = "getWorkOrderWorkLog", summary = "Work log of a finished work order",
            description = "Same visibility as the detail. Issue #109: worker, times, photos with signed links and flags, maintenance commands, stock moved per column, notes "
                    + "and resolved alerts. DONE or CANCELLED only (409 WORK_ORDER_NOT_FINISHED).")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Work log"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "WORK_ORDER_NOT_FINISHED", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkLogResponse>> workLog(@PathVariable @Parameter(description = "Work order UUID.") UUID id) {
        return ok("Work log retrieved", workLogs.get(id));
    }

    @PostMapping(value = "/api/v1/work-orders/{id}/notes", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    @Operation(operationId = "addWorkOrderNote", summary = "Add a note", description = "WORK_ORDER_EXECUTE: the assignee, or a holder of WORK_ORDER_MANAGE (issue #132); unfinished work orders only.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Work order after the action"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order (or linked alert) not found, or assigned to someone else", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Invalid transition, stale version or machine precondition (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderResponse>> note(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @RequestBody WorkOrderNoteRequest request) {
        return ok("Note added", service.addNote(id, request));
    }

    @PostMapping(value = "/api/v1/work-orders/{id}/cancel", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    @Operation(operationId = "cancelWorkOrder", summary = "Cancel a work order",
            description = "WORK_ORDER_MANAGE. Any unfinished status -> CANCELLED with a reason; the machine status is not changed. Issue #91: allowed with a column of the machine open; the response then lists it in columnOpen (warning).")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Work order after the action"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order (or linked alert) not found, or assigned to someone else", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Invalid transition, stale version or machine precondition (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderResponse>> cancel(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @RequestBody CancelWorkOrderRequest request) {
        return ok("Work order cancelled", service.cancel(id, request));
    }

    @PostMapping(value = "/api/v1/work-orders/{id}/alerts", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    @Operation(operationId = "linkWorkOrderAlert", summary = "Link an alert",
            description = "WORK_ORDER_MANAGE. An unresolved alert of the same machine (another machine: 400) not handled by another unfinished work order. "
                    + "Issue #197: an OPEN alert becomes ACKNOWLEDGED when the work order has an assignee.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Work order after the action"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order (or linked alert) not found, or assigned to someone else", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Invalid transition, stale version or machine precondition (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderResponse>> link(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @RequestBody LinkAlertRequest request) {
        return ok("Alert linked", service.linkAlert(id, request));
    }

    @DeleteMapping("/api/v1/work-orders/{id}/alerts/{alertId}")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    @Operation(operationId = "unlinkWorkOrderAlert", summary = "Unlink an alert", description = "WORK_ORDER_MANAGE. Not after DONE or CANCELLED.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Work order after the action"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order (or linked alert) not found, or assigned to someone else", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Invalid transition, stale version or machine precondition (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderResponse>> unlink(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @PathVariable @Parameter(description = "Alert UUID.") UUID alertId) {
        return ok("Alert unlinked", service.unlinkAlert(id, alertId));
    }

    private static <T> ResponseEntity<ApiResponse<T>> ok(String message, T data) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success(message, data));
    }

    private static <T> ResponseEntity<ApiResponse<T>> created(String message, T data) {
        return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store").body(ApiResponse.success(message, data));
    }
}
