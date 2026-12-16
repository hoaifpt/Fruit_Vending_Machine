package com.fruitmachine.backend.workorder.task.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

@Schema(description = "Issue #93: the task templates of a maintenance plan (replaces the current ones; empty clears them).",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record ReplacePlanTasksRequest(
        @NotNull @Size(max = 20) @Valid @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "At most 20 templates.") List<WorkOrderTaskInput> tasks) {
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
