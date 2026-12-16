package com.fruitmachine.backend.workorder.task.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(description = "Issue #93: new instructions of a task (blank or null clears them), with the task's current version.",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record UpdateWorkOrderTaskRequest(
        @Size(max = 500) @Schema(types = {"string", "null"}, maxLength = 500) String instructions,
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The task's version (stale: 409 STALE_VERSION).") Long version) {
    public UpdateWorkOrderTaskRequest {
        instructions = instructions == null || instructions.isBlank() ? null : instructions.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
