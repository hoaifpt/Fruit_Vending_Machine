package com.fruitmachine.backend.auth.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Issue #141: the signed-in user changes their own password. */
@Schema(description = "Current password, new password and the new password again. Passwords are never stored in plain text, logged or audited.")
public record ChangePasswordRequest(
        @NotBlank @Size(max = 72)
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, format = "password", accessMode = Schema.AccessMode.WRITE_ONLY, maxLength = 72) String currentPassword,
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
        return "ChangePasswordRequest[credentials=REDACTED]";
    }
}
