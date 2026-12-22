package com.fruitmachine.backend.workorder.task.dto;

import com.fruitmachine.backend.inventory.enums.InventoryStatus;
import com.fruitmachine.backend.maintenance.enums.MaintenanceCommandStatus;
import com.fruitmachine.backend.maintenance.enums.MaintenanceOperation;
import com.fruitmachine.backend.workorder.dto.WorkOrderResponse;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskStatus;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Schema(description = "Issue #93: one task of a work order with its progress and, computed now, the column operations that would be accepted.")
public record WorkOrderTaskResponse(
        UUID id, UUID workOrderId, UUID slotId,
        @Schema(example = "A") String slotCode,
        WorkOrderTaskType type,
        @Schema(nullable = true, description = "Issue #125: BATCH_BLOCKED on a REMOVE_DAMAGED task of a batch taken off sale (no inspection); else null.") com.fruitmachine.backend.maintenance.enums.MaintenanceReason reasonHint,
        WorkOrderTaskStatus status,
        @Schema(nullable = true) String instructions,
        @Schema(description = "Bowls removed for this task (commands applied once, manual removals).") int removedCount,
        @Schema(nullable = true, description = "Bowls still in scope (expired / off sale / DISPENSE_FAILED / every bowl); null when only the Staff can tell (REFILL, damaged bowls).") Long remaining,
        @Schema(nullable = true, description = "Status of the head bowl of the column (EXPIRED also when past the batch expiry); null when empty.") InventoryStatus headStatus,
        @Schema(description = "Issue #118: the lower gate of the column is open.") boolean lowerOpen,
        @Schema(description = "Issue #118: the upper gate of the column is open.") boolean upperOpen,
        @Schema(description = "Issue #118: false when the column holds bowls but none lies in the selling position: FEED_ONE is needed.") boolean headReady,
        @Schema(description = "Issue #125: finished through POST .../result (REMOVE_EXPIRED, REMOVE_DAMAGED, EMPTY_COLUMN).") boolean needsResult,
        @Schema(nullable = true, description = "Issue #125: OPEN, the count the result is compared with, computed now (expired bowls, the inspected count, bowls of "
                + "the blocked batch, every removable bowl); DONE through a result: the value it was compared with. null for the other types. Issue #158: damaged bowls "
                + "without an inspection: the sensor count of the column's lower-gate closes, null before one; EMPTY_COLUMN also counts DISPENSE_FAILED bowls and "
                + "reservations of finished orders.")
        Integer expectedCount,
        @Schema(nullable = true, description = "Issue #125: the count of the result.") Integer reportedCount,
        @Schema(nullable = true) String resultNote,
        @Schema(nullable = true, description = "Issue #125, REMOVE_DAMAGED: the damaged bowls recorded by the inspection.") Integer inspectedCount,
        @Schema(nullable = true) String inspectionNote,
        @Schema(description = "Issue #125: the sensor counted another number than the result (information only).") boolean countMismatch,
        @Schema(description = "Column controls the command endpoint would accept on this column right now (empty when none).")
        List<MaintenanceOperation> allowedOperations,
        @Schema(nullable = true, description = "Why nothing is allowed now: TASK_CLOSED, WORK_ORDER_NOT_IN_PROGRESS, MACHINE_NOT_IN_MAINTENANCE, "
                + "MACHINE_OFFLINE, MACHINE_COMMAND_IN_PROGRESS, FIRMWARE_UNSUPPORTED, SLOT_HAS_RESERVED_ITEM (issue #168: GATES_OPEN and the jam-only rule are gone; "
                + "the six controls whatever the task type, FEED_ONE no longer offered); "
                + "(INSPECTION_REQUIRED of issue #125 is no longer returned since issue #158.)")
        String blockedReason,
        @Schema(description = "Maintenance commands done for this task, oldest first.") List<TaskCommand> commands,
        @Schema(nullable = true) String skipReason,
        @Schema(nullable = true) Instant doneAt,
        @Schema(nullable = true, description = "null with doneAt: met automatically.") WorkOrderResponse.WorkOrderUser doneBy,
        @Schema(nullable = true, description = "null: added by the system.") WorkOrderResponse.WorkOrderUser createdBy,
        long version, Instant createdAt) {

    public record TaskCommand(UUID id, String commandCode, MaintenanceOperation operation, MaintenanceCommandStatus status,
            @Schema(nullable = true) Integer removedCount, @Schema(nullable = true) Instant finishedAt) { }
}
