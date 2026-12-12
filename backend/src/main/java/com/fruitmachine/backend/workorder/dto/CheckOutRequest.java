package com.fruitmachine.backend.workorder.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE, description = "Issue #109: the JSON part `data` of a check-out.")
public record CheckOutRequest(
        @NotBlank @Size(max = 2000) @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = 2000, example = "Thay servo 2") String resultNote,
        @Valid @Schema(description = "RESTOCK: a reason for each line whose loaded quantity differs from the planned one.") List<LineVariance> lineVariances) {
    public CheckOutRequest {
        resultNote = resultNote == null ? null : resultNote.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("Unknown request field");
    }
}
