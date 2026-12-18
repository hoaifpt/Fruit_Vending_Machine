package com.fruitmachine.backend.auth.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/** Issue #160 (B2b): the result of an Administrator's password reset. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AdminPasswordResetResponse(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) AdminPasswordResetRequest.Method method,
        @Schema(nullable = true, description = "EMAIL: when the link stops working (24 hours).") Instant expiresAt,
        @Schema(nullable = true, description = "TEMPORARY: the new password, 16 characters, shown this once (never stored in clear, never logged). Give it "
                + "to the user; they must change it at the next login.", example = "Kp7wQm3xTz9bHf2R") String temporaryPassword) {
    @Override
    public String toString() {
        return "AdminPasswordResetResponse[method=" + method + ", expiresAt=" + expiresAt + ", temporaryPassword=REDACTED]";
    }
}
