package com.fruitmachine.backend.auth.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/** Issue #160 (B2b): how an Administrator resets another user's password. */
@Schema(description = "EMAIL: a reset link (24 hours) is emailed, the password stays until the link is used. TEMPORARY: a new password is generated, "
        + "shown once in the answer, and must be changed at the next login.")
public record AdminPasswordResetRequest(
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "TEMPORARY") Method method) {
    public enum Method { EMAIL, TEMPORARY }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
