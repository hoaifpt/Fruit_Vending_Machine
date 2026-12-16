package com.fruitmachine.backend.workorder.task.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fruitmachine.backend.inventory.dto.InventoryQuantityDeserializer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE, description = "Issue #125: the bowls taken out of the column for this task, entered once.")
public record TaskResultRequest(
        @NotNull @Min(0) @Max(999) @JsonDeserialize(using = InventoryQuantityDeserializer.class)
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0", maximum = "999", example = "3") Integer count,
        @Size(max = 500) @Schema(types = {"string", "null"}, maxLength = 500, description = "Required when count differs from expectedCount.") String note) {
    public TaskResultRequest {
        note = note == null || note.isBlank() ? null : note.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
