package com.fruitmachine.backend.workorder.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE, description = "Issue #109: the assignee gives the work back.")
public record DeclineWorkOrderRequest(
        @NotBlank @Size(max = 500) @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = 500, example = "Hôm nay tôi nghỉ phép") String reason,
        @Schema(types = {"integer", "null"}, format = "int64", description = "Optional: the version last read (stale: 409 STALE_VERSION).") Long version) {
    public DeclineWorkOrderRequest {
        reason = reason == null ? null : reason.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
