package com.fruitmachine.backend.auth.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Issue #143: the token of a reset link, in the body (never in a query string of an API call). */
public record ResetTokenRequest(
        @NotBlank @Size(max = 128)
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = 128, accessMode = Schema.AccessMode.WRITE_ONLY,
                description = "The token from the reset link (43 characters, base64url).") String token) {
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }

    @Override
    public String toString() {
        return "ResetTokenRequest[token=REDACTED]";
    }
}
