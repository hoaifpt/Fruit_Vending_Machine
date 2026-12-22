package com.fruitmachine.backend.workorder.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE, description = "Issue #124: optional body of an accept.")
public record AcceptWorkOrderRequest(
        @Schema(types = {"integer", "null"}, format = "int64", description = "Optional: the version last read (stale: 409 STALE_VERSION).") Long version) {
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
