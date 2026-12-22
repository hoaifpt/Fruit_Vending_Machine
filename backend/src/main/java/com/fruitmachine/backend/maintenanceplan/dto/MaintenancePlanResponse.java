package com.fruitmachine.backend.maintenanceplan.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fruitmachine.backend.workorder.enums.WorkOrderPriority;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;

@Schema(description = "A maintenance plan. Dates are business-zone dates; dueTime is a local time there.")
public record MaintenancePlanResponse(UUID id, UUID machineId, String machineCode, String machineName, String title,
        @Schema(nullable = true) String instructions, int intervalDays,
        @Schema(nullable = true, description = "Issue #128: DAILY, WEEKLY, MONTHLY or YEARLY by the calendar; null: every intervalDays.") com.fruitmachine.backend.maintenanceplan.enums.RepeatUnit repeatUnit,
        int leadDays,
        @JsonFormat(pattern = "HH:mm") @Schema(type = "string", example = "17:00") LocalTime dueTime,
        WorkOrderPriority priority,
        @Schema(nullable = true) PlanUser defaultAssignee,
        LocalDate nextDueDate, boolean active,
        @Schema(description = "next due date passed and no unfinished work order.") boolean overdue,
        @Schema(nullable = true, description = "The unfinished work order of the plan, if any.") PlanWorkOrder currentWorkOrder,
        @Schema(nullable = true) Instant lastCompletedAt,
        PlanUser createdBy,
        @Schema(description = "Issue #82: checklist template copied into every generated work order (empty = none).") java.util.List<PlanChecklistItemResponse> checklist,
        @Schema(description = "Issue #93: task templates copied into every generated work order (empty = none).") java.util.List<PlanTaskResponse> tasks,
        @Schema(description = "Issue #101: the plan has no default assignee, or the one it has may no longer receive its work orders (inactive, "
                + "or missing WORK_ORDER_EXECUTE, or MAINTENANCE_COMMAND_EXECUTE when the plan has tasks): its work orders are generated "
                + "unassigned until it is changed.") boolean needsAssignee,
        @Schema(nullable = true, description = "Issue #101: when the next work order will be created: nextDueDate - leadDays at 00:00 in the "
                + "business zone, or now when the occurrence is already due and has no work order yet; null for an inactive plan or while "
                + "the occurrence's work order is unfinished.") Instant generationAt,
        @Schema(nullable = true, allowableValues = {"GENERATED", "MACHINE_INACTIVE", "PLAN_HAS_OPEN_WORK_ORDER", "OCCURRENCE_ALREADY_GENERATED",
                "ASSIGNEE_NOT_VALID", "OCCURRENCE_CANCELLED"}, description = "Issue #101: outcome of the last generation attempt of a due occurrence: GENERATED; "
                + "ASSIGNEE_NOT_VALID (generated but unassigned); MACHINE_INACTIVE, PLAN_HAS_OPEN_WORK_ORDER or OCCURRENCE_ALREADY_GENERATED "
                + "(no work order). Issue #134: OCCURRENCE_CANCELLED: the occurrence's work order was cancelled; nextDueDate is kept and the scheduled "
                + "run does not generate it again: generate-now re-creates it, or move nextDueDate. Null until the first attempt.") String lastGenerationNote,
        @Schema(nullable = true, description = "Issue #101: when lastGenerationNote was recorded.") Instant lastGenerationAt,
        @Schema(nullable = true, description = "Issue #101: the work order this request created (create, update, activate of a due plan); "
                + "null otherwise and in every read.") PlanWorkOrder generatedWorkOrder,
        long version, Instant createdAt, Instant updatedAt) {

    /** Issue #101: the same plan with the work order the request just created. */
    public MaintenancePlanResponse withGenerated(PlanWorkOrder generated) {
        return new MaintenancePlanResponse(id, machineId, machineCode, machineName, title, instructions, intervalDays, repeatUnit, leadDays, dueTime, priority,
                defaultAssignee, nextDueDate, active, overdue, currentWorkOrder, lastCompletedAt, createdBy, checklist, tasks, needsAssignee,
                generationAt, lastGenerationNote, lastGenerationAt, generated, version, createdAt, updatedAt);
    }

    public record PlanUser(UUID id, String fullName) { }

    public record PlanWorkOrder(UUID id, String code, String status) { }

    public record PlanTaskResponse(UUID id, UUID slotId, String slotCode, com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType type,
            @Schema(nullable = true, description = "Issue #118, REMOVE: which bowls; null: the whole column.") com.fruitmachine.backend.maintenance.enums.MaintenanceReason reasonHint,
            @Schema(nullable = true) String instructions) { }
}
