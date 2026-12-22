package com.fruitmachine.backend.maintenanceplan.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fruitmachine.backend.inventory.dto.InventoryQuantityDeserializer;
import com.fruitmachine.backend.workorder.enums.WorkOrderPriority;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;

@Schema(description = "A recurring maintenance plan. Dates are business-zone (Asia/Ho_Chi_Minh) dates, dueTime a local time there.",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record CreateMaintenancePlanRequest(
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED, format = "uuid") UUID machineId,
        @NotBlank @Size(max = 200) @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = 200, example = "Vệ sinh khoang lạnh") String title,
        @Size(max = 2000) @Schema(types = {"string", "null"}, maxLength = 2000, example = "Lau khay, kiểm tra gioăng") String instructions,
        @Min(1) @Max(365) @JsonDeserialize(using = InventoryQuantityDeserializer.class)
        @Schema(types = {"integer", "null"}, minimum = "1", maximum = "365", example = "7", description = "Every N days; required without repeatUnit. With repeatUnit it is stored as "
                + "1 / 7 / 30 / 365.") Integer intervalDays,
        @Schema(types = {"string", "null"}, allowableValues = {"DAILY", "WEEKLY", "MONTHLY", "YEARLY"}, description = "Issue #128: repeat by the calendar "
                + "(MONTHLY 31/01 -> 28/02). Other values: 400 fieldErrors.repeatUnit.") String repeatUnit,
        @Min(0) @Max(30) @JsonDeserialize(using = InventoryQuantityDeserializer.class)
        @Schema(types = {"integer", "null"}, minimum = "0", maximum = "30", description = "Days before the due date the work order is created; < intervalDays. Default 0.", example = "1") Integer leadDays,
        @JsonFormat(pattern = "HH:mm") @Schema(types = {"string", "null"}, pattern = "^[0-2][0-9]:[0-5][0-9]$", description = "Default 17:00.", example = "17:00") LocalTime dueTime,
        @Schema(types = {"string", "null"}, description = "Default NORMAL.") WorkOrderPriority priority,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, format = "uuid", description = "Issue #101: required (400 DEFAULT_ASSIGNEE_REQUIRED). "
                + "The Staff member who receives every generated work order: an ACTIVE user holding WORK_ORDER_EXECUTE (400 DEFAULT_ASSIGNEE_NOT_VALID).") UUID defaultAssigneeId,
        @Schema(types = {"string", "null"}, format = "date", description = "Today or later; default today + intervalDays (a 7-day plan then creates "
                + "its first work order in 7 - leadDays days). A plan that is due at once (firstDueDate - leadDays <= today) creates its work order in "
                + "this request.", example = "2026-11-20") LocalDate firstDueDate,
        @jakarta.validation.constraints.Size(max = 30) @jakarta.validation.Valid
        @Schema(types = {"array", "null"}, description = "Issue #164 (PLAN-1): the checklist template (0..30 items, the rules of PUT …/checklist); saved before the work order generated in this request.")
        java.util.List<com.fruitmachine.backend.workorder.evidence.dto.ChecklistItemInput> checklist,
        @jakarta.validation.constraints.Size(max = 20) @jakarta.validation.Valid
        @Schema(types = {"array", "null"}, description = "Issue #164 (PLAN-1): the column task templates (the rules of PUT …/tasks); saved before the work order generated in this request.")
        java.util.List<com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskInput> tasks) {
    public CreateMaintenancePlanRequest {
        title = title == null ? null : title.strip();
        instructions = instructions == null || instructions.isBlank() ? null : instructions.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
