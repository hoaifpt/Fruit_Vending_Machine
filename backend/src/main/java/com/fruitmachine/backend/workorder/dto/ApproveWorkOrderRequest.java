package com.fruitmachine.backend.workorder.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE, description = "Issue #82: approve a PENDING_REVIEW work order.")
public record ApproveWorkOrderRequest(
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The version the reviewer looked at (stale: 409 STALE_VERSION).") Long version,
        @Size(max = 1000) @Schema(types = {"string", "null"}, maxLength = 1000, example = "Ảnh rõ, đúng máy") String note) {
    public ApproveWorkOrderRequest {
        note = note == null || note.isBlank() ? null : note.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("Unknown request field");
    }
}
