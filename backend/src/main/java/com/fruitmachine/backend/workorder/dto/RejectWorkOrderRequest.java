package com.fruitmachine.backend.workorder.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE, description = "Issue #82: send a PENDING_REVIEW work order back to the assignee.")
public record RejectWorkOrderRequest(
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The version the reviewer looked at (stale: 409 STALE_VERSION).") Long version,
        @NotBlank @Size(max = 1000) @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = 1000, example = "Ảnh tại máy không thấy mã máy, chụp lại") String reason) {
    public RejectWorkOrderRequest {
        reason = reason == null ? null : reason.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("Unknown request field");
    }
}
