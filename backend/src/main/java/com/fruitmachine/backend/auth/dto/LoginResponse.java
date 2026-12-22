package com.fruitmachine.backend.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record LoginResponse(
        @Schema(description = "Signed HS256 JWT access token. Never log or share it.", requiredMode = Schema.RequiredMode.REQUIRED)
        String accessToken,
        @Schema(allowableValues = "Bearer", requiredMode = Schema.RequiredMode.REQUIRED)
        String tokenType,
        @Schema(description = "Access token lifetime in seconds (issue #141: 900 by default)", example = "900", minimum = "1", maximum = "86400",
                requiredMode = Schema.RequiredMode.REQUIRED)
        long expiresIn,
        @Schema(description = "Issue #141: opaque refresh token (43 characters). Send it to POST /auth/refresh before the access token expires; it is "
                + "rotated on every use and a reused one ends the session. Never log or share it.", requiredMode = Schema.RequiredMode.REQUIRED)
        String refreshToken,
        @Schema(description = "Issue #141: end of the login session (absolute, login + 7 days by default); after it the user signs in again.",
                requiredMode = Schema.RequiredMode.REQUIRED)
        java.time.Instant refreshExpiresAt,
        @Schema(description = "Issue #160: the password was reset by an administrator (temporary password): only POST /auth/change-password, GET /auth/me, "
                + "logout and refresh work (403 PASSWORD_CHANGE_REQUIRED otherwise) until it is changed.", requiredMode = Schema.RequiredMode.REQUIRED)
        boolean mustChangePassword) {
    public LoginResponse(String accessToken, String tokenType, long expiresIn) {
        this(accessToken, tokenType, expiresIn, null, null, false);
    }

    @Override
    public String toString() {
        return "LoginResponse[accessToken=REDACTED, tokenType=" + tokenType + ", expiresIn=" + expiresIn + ", refreshToken=REDACTED, refreshExpiresAt="
                + refreshExpiresAt + ", mustChangePassword=" + mustChangePassword + "]";
    }
}
