package com.fruitmachine.backend.auth.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Issue #141: the refresh token to exchange (refresh) or to end (logout). */
@Schema(description = "A refresh token from login, refresh or change-password. Never log or share it.")
public record RefreshTokenRequest(
        @NotBlank @Size(max = 128)
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = 128, accessMode = Schema.AccessMode.WRITE_ONLY,
                description = "Opaque refresh token (43 characters, base64url).") String refreshToken) {
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }

    @Override
    public String toString() {
        return "RefreshTokenRequest[refreshToken=REDACTED]";
    }
}
