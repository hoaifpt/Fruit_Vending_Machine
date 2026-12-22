package com.fruitmachine.backend.workorder.task.controller;

import com.fruitmachine.backend.common.response.ApiErrorResponse;
import com.fruitmachine.backend.common.response.ApiResponse;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.workorder.controller.WorkOrderController;
import com.fruitmachine.backend.workorder.task.dto.SkipWorkOrderTaskRequest;
import com.fruitmachine.backend.workorder.task.dto.UpdateWorkOrderTaskRequest;
import com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskAddedResponse;
import com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskInput;
import com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskResponse;
import com.fruitmachine.backend.workorder.task.service.WorkOrderTaskService;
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

/** Issue #93: per-slot tasks of a work order. */
@RestController
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
@Tag(name = WorkOrderController.TAG, description = WorkOrderController.TAG_DESCRIPTION)
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Malformed UUID or invalid body (codes: ASSIGNEE_CANNOT_OPERATE)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid/expired Bearer token or unavailable account; kiosk keys are not accepted", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Authenticated account lacks the WORK_ORDER_* permission of the operation; or (issue #132) 403 NOT_ASSIGNEE: the caller sees the work order but is not its assignee", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order or task not found, or not visible to the caller (one who can see it but is not its assignee: 403 NOT_ASSIGNEE)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server error; no internal details", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
})
public class WorkOrderTaskController {
    private static final String TASKS = "/api/v1/work-orders/{id}/tasks";
    private static final String TASK = TASKS + "/{taskId}";

    private final WorkOrderTaskService service;

    @GetMapping(TASKS)
    @PreAuthorize(Permissions.HAS_WORK_ORDER_READ_ASSIGNED)
    @Operation(operationId = "listWorkOrderTasks", summary = "List the tasks of a work order",
            description = "WORK_ORDER_READ_ASSIGNED (own work orders; WORK_ORDER_READ_ALL: any). Per task: progress (removedCount, remaining), head status, "
                    + "the gates (lowerOpen, upperOpen, headReady), the column controls that make sense now (allowedOperations) or why none "
                    + "(blockedReason), and the commands done for it. Ordered by slot code, then type.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Tasks of the work order")
    public ResponseEntity<ApiResponse<List<WorkOrderTaskResponse>>> list(@PathVariable @Parameter(description = "Work order UUID.") UUID id) {
        return ok("Work order tasks", service.list(id));
    }

    @PostMapping(value = TASKS, consumes = "application/json")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    @Operation(operationId = "addWorkOrderTask", summary = "Add a task to a work order",
            description = "WORK_ORDER_MANAGE. Work order not DONE or CANCELLED (409 INVALID_WORK_ORDER_TRANSITION); slot of its machine "
                    + "(400); issue #168: a type the work order type takes (RESTOCK: REMOVE_EXPIRED, EMPTY_COLUMN, REFILL; MAINTENANCE: GATE_SERVICE, EMPTY_COLUMN; "
                    + "INCIDENT: REMOVE_JAMMED, REMOVE_DAMAGED), else 400 TASK_TYPE_NOT_ALLOWED with params workOrderType, taskType, allowed and fieldErrors.type; one task per slot and type (409 TASK_DUPLICATE); an assignee without MAINTENANCE_COMMAND_EXECUTE is 400 "
                    + "ASSIGNEE_CANNOT_OPERATE. Added to an IN_PROGRESS work order, the assignee is notified. Issue #118: types REFILL, REMOVE "
                    + "(optional reasonHint) and CLEAR_JAM; issue #125: REFILL, REMOVE_EXPIRED, REMOVE_DAMAGED (reasonHint BATCH_BLOCKED: a batch taken off sale), EMPTY_COLUMN, "
                    + "REMOVE_JAMMED, GATE_SERVICE; REMOVE and CLEAR_JAM are 400 TASK_TYPE_RETIRED.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Task added"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "TASK_DUPLICATE or INVALID_WORK_ORDER_TRANSITION (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderTaskAddedResponse>> add(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @RequestBody WorkOrderTaskInput request) {
        return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store").body(ApiResponse.success("Work order task added", service.add(id, request)));
    }

    @PatchMapping(value = TASK, consumes = "application/json")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    @Operation(operationId = "updateWorkOrderTask", summary = "Change the instructions of a task",
            description = "WORK_ORDER_MANAGE. Same work order states as adding; the task's version (409 STALE_VERSION when stale).")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Task after the change"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "STALE_VERSION or INVALID_WORK_ORDER_TRANSITION (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderTaskResponse>> update(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @PathVariable @Parameter(description = "Task UUID.") UUID taskId, @RequestBody UpdateWorkOrderTaskRequest request) {
        return ok("Work order task updated", service.update(id, taskId, request));
    }

    @DeleteMapping(TASK)
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    @Operation(operationId = "deleteWorkOrderTask", summary = "Remove a task",
            description = "WORK_ORDER_MANAGE. Only while no bowl was removed and no command or removal refers to it (409 TASK_IN_USE: skip it instead).")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "204", description = "Task removed"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "TASK_IN_USE or INVALID_WORK_ORDER_TRANSITION (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<Void> delete(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @PathVariable @Parameter(description = "Task UUID.") UUID taskId) {
        service.delete(id, taskId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping(TASK + "/done")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    @Operation(operationId = "completeWorkOrderTask", summary = "Mark a task done",
            description = "WORK_ORDER_EXECUTE, the assignee, work order IN_PROGRESS (409 WORK_ORDER_NOT_IN_PROGRESS). OPEN tasks only (409 TASK_NOT_OPEN). "
                    + "Issue #125: REMOVE_EXPIRED, REMOVE_DAMAGED and EMPTY_COLUMN finish through their result (409 RESULT_REQUIRED). The others need every gate of "
                    + "the column closed (409 TASK_CONDITION_NOT_MET); REMOVE_JAMMED also no jammed bowl and a bowl in the selling position. REFILL (restock lines "
                    + "loaded as planned) and REMOVE_JAMMED also complete by themselves.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Task DONE"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "TASK_NOT_OPEN, TASK_CONDITION_NOT_MET or WORK_ORDER_NOT_IN_PROGRESS (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderTaskResponse>> done(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @PathVariable @Parameter(description = "Task UUID.") UUID taskId) {
        return ok("Work order task done", service.done(id, taskId));
    }

    @PostMapping(value = TASK + "/skip", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    @Operation(operationId = "skipWorkOrderTask", summary = "Skip a task with a reason",
            description = "WORK_ORDER_EXECUTE, the assignee, work order IN_PROGRESS. OPEN tasks only (409 TASK_NOT_OPEN), with or without progress. "
                    + "The reason stays in the history.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Task SKIPPED"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "TASK_NOT_OPEN or WORK_ORDER_NOT_IN_PROGRESS (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderTaskResponse>> skip(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @PathVariable @Parameter(description = "Task UUID.") UUID taskId, @RequestBody SkipWorkOrderTaskRequest request) {
        return ok("Work order task skipped", service.skip(id, taskId, request));
    }

    @PostMapping(TASK + "/reopen")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    @Operation(operationId = "reopenWorkOrderTask", summary = "Reopen a task",
            description = "WORK_ORDER_EXECUTE, the assignee, work order IN_PROGRESS. A SKIPPED task, or one marked DONE by hand, becomes OPEN again; "
                    + "a task met automatically, or finished through its result (issue #125), cannot be reopened (409 TASK_NOT_REOPENABLE).")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Task OPEN"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "TASK_NOT_REOPENABLE or WORK_ORDER_NOT_IN_PROGRESS (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderTaskResponse>> reopen(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @PathVariable @Parameter(description = "Task UUID.") UUID taskId) {
        return ok("Work order task reopened", service.reopen(id, taskId));
    }

    @PostMapping(value = TASK + "/inspection", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    @Operation(operationId = "inspectWorkOrderTask", summary = "Record the damaged bowls found (optional)",
            description = "Issue #125. WORK_ORDER_EXECUTE, the assignee (issue #132; another caller: 403 NOT_ASSIGNEE or 404); work order IN_PROGRESS (409 WORK_ORDER_NOT_IN_PROGRESS); task OPEN (409 TASK_NOT_OPEN); "
                    + "REMOVE_DAMAGED without BATCH_BLOCKED only (409 INSPECTION_NOT_NEEDED). count 0..999, at most the bowls in the column (400 fieldErrors.count), note "
                    + "required. May be sent again while the task is OPEN (overwrites). Issue #158: optional; the gates open without it, and the result is compared with "
                    + "this count when there is one, else with the sensor count.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Task with the inspection"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "TASK_NOT_OPEN, INSPECTION_NOT_NEEDED or WORK_ORDER_NOT_IN_PROGRESS (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderTaskResponse>> inspect(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @PathVariable @Parameter(description = "Task UUID.") UUID taskId, @jakarta.validation.Valid @RequestBody com.fruitmachine.backend.workorder.task.dto.TaskInspectionRequest request) {
        return ok("Work order task inspected", service.inspect(id, taskId, request));
    }

    @PostMapping(value = TASK + "/result", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    @Operation(operationId = "resultWorkOrderTask", summary = "Enter the bowls taken out for a task (once)",
            description = "Issue #125. WORK_ORDER_EXECUTE, the assignee (issue #132; another caller: 403 NOT_ASSIGNEE or 404); IN_PROGRESS; task OPEN; REMOVE_EXPIRED, REMOVE_DAMAGED and EMPTY_COLUMN only (409 "
                    + "RESULT_NOT_NEEDED). Issue #168 (SENSOR-1): expectedCount from stock only (REMOVE_EXPIRED: expired bowls; EMPTY_COLUMN and BATCH_BLOCKED: removable "
                    + "bowls); damaged bowls (REMOVE_DAMAGED) are counted by the person: no comparison, note optional, the stored expectedCount is the count. Every gate of the column closed (409 COLUMN_OPEN), "
                    + "no command of the machine running (409 MACHINE_COMMAND_IN_PROGRESS). count at most the AVAILABLE and EXPIRED bowls of the column, for EMPTY_COLUMN "
                    + "and BATCH_BLOCKED also its DISPENSE_FAILED bowls and the RESERVED bowls of finished orders, taken first (issue #158; a live order's bowl never) "
                    + "(400 fieldErrors.count); a count other than expectedCount needs a note (400 fieldErrors.note, code REQUIRED). Effect: count bowls REMOVED (the task's own first, then from the head), the task "
                    + "DONE with expectedCount, reportedCount and countMismatch false; bowls left after CLOSE_LOWER was the column's last close: headReady false (open and "
                    + "close the upper gate). Issue #168 (FLOW-4e): task types per work order type: RESTOCK REMOVE_EXPIRED, EMPTY_COLUMN, REFILL; MAINTENANCE "
                    + "GATE_SERVICE, EMPTY_COLUMN; INCIDENT REMOVE_JAMMED, REMOVE_DAMAGED (else 400 TASK_TYPE_NOT_ALLOWED on adding).")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Task DONE"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "TASK_NOT_OPEN, RESULT_NOT_NEEDED, COLUMN_OPEN, MACHINE_COMMAND_IN_PROGRESS or WORK_ORDER_NOT_IN_PROGRESS (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderTaskResponse>> result(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @PathVariable @Parameter(description = "Task UUID.") UUID taskId, @jakarta.validation.Valid @RequestBody com.fruitmachine.backend.workorder.task.dto.TaskResultRequest request) {
        return ok("Work order task result recorded", service.result(id, taskId, request));
    }

    private static <T> ResponseEntity<ApiResponse<T>> ok(String message, T data) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success(message, data));
    }
}
