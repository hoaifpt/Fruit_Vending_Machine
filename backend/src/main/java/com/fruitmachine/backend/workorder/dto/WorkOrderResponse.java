package com.fruitmachine.backend.workorder.dto;

import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.alert.enums.AlertStatus;
import com.fruitmachine.backend.alert.enums.AlertType;
import com.fruitmachine.backend.workorder.enums.WorkOrderPriority;
import com.fruitmachine.backend.workorder.enums.WorkOrderSource;
import com.fruitmachine.backend.workorder.enums.WorkOrderStatus;
import com.fruitmachine.backend.workorder.enums.WorkOrderType;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Schema(description = "A work order. version is sent back on edit, assign, unassign, cancel and checklist changes.")
public record WorkOrderResponse(
        UUID id,
        @Schema(example = "WO-20261113-K7QF") String code,
        WorkOrderType type, WorkOrderSource source,
        UUID machineId, String machineCode, String machineName,
        @Schema(description = "Issue #124: the machine status now (after a check-out: whether it sells again).") com.fruitmachine.backend.machine.enums.MachineStatus machineStatus,
        String title,
        @Schema(nullable = true) String description,
        WorkOrderPriority priority, WorkOrderStatus status,
        @Schema(nullable = true) WorkOrderUser assignee,
        @Schema(nullable = true, description = "Issue #89: whether the assignee may operate the machine's columns (holds MAINTENANCE_COMMAND_EXECUTE). "
                + "false warns that the assignee cannot do column work (remove, empty, refill gate, reconcile); Staff and Admin both hold it "
                + "since issue #104; null when unassigned.") Boolean canOperateMachine,
        @Schema(nullable = true, description = "null = created by the system.") WorkOrderUser createdBy,
        @Schema(nullable = true) Instant dueAt,
        @Schema(description = "Due time passed while unfinished.") boolean overdue,
        @Schema(nullable = true, description = "Issue #109: when the current assignee accepted it.") Instant acceptedAt,
        @Schema(nullable = true, description = "= checkedInAt since issue #109.") Instant startedAt,
        @Schema(nullable = true, description = "Issue #109; null on work orders started before check-in existed.") Instant checkedInAt,
        @Schema(nullable = true, description = "Issue #109; null on work orders finished before check-out existed.") Instant checkedOutAt,
        @Schema(nullable = true) Instant completedAt,
        @Schema(nullable = true) WorkOrderUser completedBy,
        @Schema(nullable = true) String resultNote,
        @Schema(nullable = true) Instant cancelledAt,
        @Schema(nullable = true) WorkOrderUser cancelledBy,
        @Schema(nullable = true) String cancelReason,
        List<WorkOrderLinkedAlert> linkedAlerts,
        @Schema(description = "Issue #74: customer reports attached to this work order (oldest first).") List<WorkOrderLinkedReport> linkedReports,
        @Schema(nullable = true, description = "Issue #68: RESTOCK work orders only.") WorkOrderRestockSummary restockSummary,
        @Schema(nullable = true, description = "Issue #70: the maintenance plan of a SCHEDULE work order.") WorkOrderPlan maintenancePlan,
        @Schema(nullable = true, description = "Issue #70: the plan occurrence (business-zone date) of a SCHEDULE work order.") java.time.LocalDate scheduledFor,
        @Schema(nullable = true, description = "Issue #82: last submission for review.") Instant submittedAt,
        @Schema(nullable = true) WorkOrderUser submittedBy,
        @Schema(nullable = true, description = "Issue #82: last approval or rejection.") Instant reviewedAt,
        @Schema(nullable = true) WorkOrderUser reviewedBy,
        @Schema(nullable = true, description = "Approval note, or the reason of the last rejection.") String reviewNote,
        @Schema(description = "Issue #82: how often the work was sent back.") int rejectionCount,
        @Schema(description = "Issue #82: checklist items in order (empty when the work order has none).") List<WorkOrderChecklistItemResponse> checklist,
        @Schema(description = "Issue #93: how many tasks are open, done and skipped (all 0 without tasks).") com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskSummary taskSummary,
        @Schema(description = "Issue #93: started before tasks existed; column operations need no task and the Staff chooses the reason.") boolean legacyColumnScope,
        @Schema(nullable = true, description = "Issue #91, cancel response only: columns of the machine with a gate still open (issue #118); "
                + "a warning, the cancel succeeded. null otherwise.", example = "[\"A\"]") List<String> columnOpen,
        long version, Instant createdAt, Instant updatedAt) {

    public record WorkOrderUser(UUID id, String fullName) { }

    public record WorkOrderPlan(UUID id, String title) { }

    public record WorkOrderLinkedAlert(UUID id, AlertType type, AlertSeverity severity, AlertStatus status, String title) { }

    /** Code, type, verdict and status only: no customer contact data on work orders. */
    public record WorkOrderLinkedReport(UUID id, String code, String type, String verdict, String status) { }
}
