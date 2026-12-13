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
        @Schema(nullable = true, description = "Issue #118, REMOVE: EXPIRED, DAMAGED or BATCH_BLOCKED; null: the whole column.") com.fruitmachine.backend.maintenance.enums.MaintenanceReason reasonHint,
        WorkOrderTaskStatus status,
        @Schema(nullable = true) String instructions,
        @Schema(description = "Bowls removed for this task (commands applied once, manual removals).") int removedCount,
        @Schema(nullable = true, description = "Bowls still in scope (expired / off sale / DISPENSE_FAILED / every bowl); null when only the Staff can tell (REFILL, damaged bowls).") Long remaining,
        @Schema(nullable = true, description = "Status of the head bowl of the column (EXPIRED also when past the batch expiry); null when empty.") InventoryStatus headStatus,
        @Schema(description = "Issue #118: the lower gate of the column is open.") boolean lowerOpen,
        @Schema(description = "Issue #118: the upper gate of the column is open.") boolean upperOpen,
        @Schema(description = "Issue #118: false when the column holds bowls but none lies in the selling position: FEED_ONE is needed.") boolean headReady,
        @Schema(description = "Maintenance command operations the command endpoint would accept for this task right now (empty when none).")
        List<MaintenanceOperation> allowedOperations,
        @Schema(nullable = true, description = "Why nothing is allowed now: TASK_CLOSED, WORK_ORDER_NOT_IN_PROGRESS, MACHINE_NOT_IN_MAINTENANCE, "
                + "MACHINE_OFFLINE, MACHINE_COMMAND_IN_PROGRESS, FIRMWARE_UNSUPPORTED, GATES_OPEN (another column has its lower gate open), SLOT_HAS_RESERVED_ITEM.")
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
