package com.fruitmachine.backend.workorder.evidence.dto;

import com.fruitmachine.backend.workorder.dto.WorkOrderChecklistItemResponse;
import com.fruitmachine.backend.workorder.dto.WorkOrderResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Schema(description = "Issue #82: everything a reviewer needs to approve or reject a work order.")
public record WorkOrderReviewResponse(
        @Schema(description = "The work order: result note, linked alerts (current state), restock summary, checklist, review fields.") WorkOrderResponse workOrder,
        @Schema(description = "Checklist items with their CHECKLIST photos.") List<ReviewChecklistItem> checklist,
        AttachmentGroups attachments,
        @Schema(description = "Evidence rules not met now (code -> what is missing); empty when a submit would pass them.") Map<String, String> missingEvidence,
        MachineActivity machineActivity,
        @Schema(description = "Earlier rejections, oldest first.") List<Rejection> previousRejections,
        @Schema(description = "Issue #93: the tasks with their progress, skip reasons and commands (summary in workOrder.taskSummary).")
        List<com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskResponse> tasks) {

    public record ReviewChecklistItem(WorkOrderChecklistItemResponse item, List<WorkOrderAttachmentResponse> photos) { }

    public record AttachmentGroups(List<WorkOrderAttachmentResponse> atMachine, List<WorkOrderAttachmentResponse> before,
            List<WorkOrderAttachmentResponse> after, List<WorkOrderAttachmentResponse> checklist) { }

    @Schema(description = "What the machine reported while the work order was worked on: from the first start to the last submission (to = null: "
            + "still being worked on, everything so far). At most 200 rows of each list.")
    public record MachineActivity(@Schema(nullable = true, description = "First start; null when never started.") Instant from,
            @Schema(nullable = true) Instant to,
            List<MaintenanceCommandActivity> maintenanceCommands, List<MachineEventActivity> machineEvents) { }

    public record MaintenanceCommandActivity(UUID id, String commandCode, String operation, String status, @Schema(nullable = true) String slotCode,
            @Schema(nullable = true) String reason, @Schema(nullable = true) Integer removedCount, Instant createdAt, @Schema(nullable = true) Instant finishedAt) { }

    public record MachineEventActivity(String eventType, Instant createdAt) { }

    public record Rejection(@Schema(nullable = true) WorkOrderResponse.WorkOrderUser reviewer, String reason, Instant rejectedAt) { }
}
