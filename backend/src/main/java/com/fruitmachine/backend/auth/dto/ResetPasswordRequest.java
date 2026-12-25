package com.fruitmachine.backend.auth.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Issue #143: a new password set through a reset link. */
public record ResetPasswordRequest(
        @NotBlank @Size(max = 128)
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = 128, accessMode = Schema.AccessMode.WRITE_ONLY,
                description = "The token from the reset link.") String token,
        @NotBlank @Size(max = 72)
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, format = "password", accessMode = Schema.AccessMode.WRITE_ONLY, maxLength = 72,
                description = "At least PASSWORD_MIN_LENGTH (default 12) characters and at most 72 UTF-8 bytes; different from the current one.") String newPassword,
        @NotBlank @Size(max = 72)
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, format = "password", accessMode = Schema.AccessMode.WRITE_ONLY, maxLength = 72,
                description = "The new password again.") String confirmNewPassword) {
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }

    @Override
    public String toString() {
        return "ResetPasswordRequest[credentials=REDACTED]";
    }
}
