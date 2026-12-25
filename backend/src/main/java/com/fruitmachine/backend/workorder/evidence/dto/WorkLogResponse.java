package com.fruitmachine.backend.workorder.evidence.dto;

import com.fruitmachine.backend.workorder.dto.WorkOrderResponse.WorkOrderUser;
import com.fruitmachine.backend.workorder.enums.WorkOrderStatus;
import com.fruitmachine.backend.workorder.enums.WorkOrderType;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Schema(description = "Issue #109: what was done under a finished work order. Photo links are signed and expire after a few minutes: read again for fresh ones.")
public record WorkLogResponse(
        WorkLogWorkOrder workOrder,
        @Schema(nullable = true, description = "Who did the work (the last assignee); null when it was cancelled unassigned.") WorkOrderUser assignee,
        @Schema(nullable = true) Instant assignedAt,
        @Schema(nullable = true) Instant acceptedAt,
        @Schema(nullable = true, description = "Check-in (the start, for work orders from before check-in existed).") Instant checkedInAt,
        @Schema(nullable = true, description = "Check-out (the submission or completion, for work orders from before check-out existed).") Instant checkedOutAt,
        @Schema(nullable = true, description = "Whole minutes between check-in and check-out.") Long durationMinutes,
        @Schema(nullable = true) WorkOrderAttachmentResponse checkInPhoto,
        @Schema(description = "Issue #124: every check-out photo, oldest first.") List<WorkOrderAttachmentResponse> checkOutPhotos,
        @Schema(description = "Every other photo not removed, oldest first.") List<WorkOrderAttachmentResponse> otherPhotos,
        @Schema(description = "Maintenance commands sent under the work order, oldest first.") List<WorkLogCommand> commands,
        @Schema(description = "Bowls moved per column; columns without any movement or sensor count are left out.") List<WorkLogStock> slots,
        @Schema(description = "Notes in time order: check-in note, notes, result or cancel reason.") List<WorkLogNote> notes,
        @Schema(description = "Linked alerts this work order resolved.") List<WorkLogAlert> resolvedAlerts) {

    public record WorkLogWorkOrder(UUID id, String code, WorkOrderType type, WorkOrderStatus status, String machineCode) { }

    public record WorkLogCommand(@Schema(nullable = true) String columnCode, String operation, String status, @Schema(description = "When it was sent.") Instant at,
            @Schema(nullable = true) Instant finishedAt, @Schema(nullable = true) String failureReason,
            @Schema(nullable = true, description = "Bowls the person entered when the gate was closed (issue #118).") Integer removedCount,
            @Schema(nullable = true, description = "Bowls the sensor counted while the gate was open.") Integer bowlCount,
            @Schema(description = "Issue #118: the sensor or the stock differs from what was entered; to be checked.") boolean countMismatch) { }

    public record WorkLogStock(String columnCode, long loaded, long removed,
            @Schema(description = "History, no longer written (issue #208): jammed bowls handed to their customers (issue #116).") long handedToCustomer,
            @Schema(nullable = true, description = "Bowls the machine counted while emptying the column; null when it reported none.") Long sensorCount) { }

    public record WorkLogNote(Instant at, @Schema(nullable = true, description = "null = the system.") WorkOrderUser author, String note) { }

    public record WorkLogAlert(UUID id, String type) { }
}
