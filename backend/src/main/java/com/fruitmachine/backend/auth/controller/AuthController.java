package com.fruitmachine.backend.auth.controller;

import com.fruitmachine.backend.auth.dto.CurrentUserResponse;
import com.fruitmachine.backend.auth.dto.LoginRequest;
import com.fruitmachine.backend.auth.dto.LoginResponse;
import com.fruitmachine.backend.auth.dto.ChangePasswordRequest;
import com.fruitmachine.backend.auth.dto.RefreshTokenRequest;
import com.fruitmachine.backend.auth.service.AuthService;
import com.fruitmachine.backend.common.response.ApiErrorResponse;
import com.fruitmachine.backend.common.response.ApiResponse;
import com.fruitmachine.backend.security.permission.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
@Tag(name = "Auth", description = "Management authentication. Login is public; GET /me returns the signed-in user with their current permissions. ADMIN holds every "
        + "permission, STAFF a fixed field set; both are set by migrations (issue #104). Issue #141: login returns a 15-minute access token and a refresh "
        + "token (session of 7 days from the login); POST /refresh rotates it, POST /logout ends the session, POST /change-password changes the caller's "
        + "own password and signs out every other session. 401 codes: INVALID_REFRESH_TOKEN, REFRESH_TOKEN_EXPIRED; 429 TOO_MANY_ATTEMPTS.")
public class AuthController {
    private final AuthService auth;

    @PostMapping(value = "/login", consumes = "application/json", produces = "application/json")
    @Operation(operationId = "login", summary = "Login using email and password",
            description = "Public endpoint. Only ACTIVE accounts may login. Returns an access token (JWT, JWT_EXPIRATION_SECONDS, 900 by default) and "
                    + "(issue #141) a refresh token with the end of the session (refreshExpiresAt, login + JWT_REFRESH_EXPIRATION_SECONDS, 7 days by default). "
                    + "Send it as `Authorization: Bearer YOUR_ACCESS_TOKEN` for protected APIs. Existing users must have BCrypt password hashes. "
                    + "Unknown email, incorrect password, INACTIVE and LOCKED accounts return the same generic 401. "
                    + "Do not attach an expired/invalid Authorization header to this public endpoint.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Authenticated; response is not cacheable"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Missing/malformed JSON or invalid email/password",
                content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Invalid email or password, unavailable account, or invalid Bearer header",
                content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server error; no internal details",
                content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<LoginResponse>> login(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").header("Pragma", "no-cache")
                .body(ApiResponse.success("Login successful", auth.login(request)));
    }

    @PostMapping(value = "/refresh", consumes = "application/json", produces = "application/json")
    @Operation(operationId = "refreshToken", summary = "Exchange a refresh token for a new access and refresh token",
            description = "Issue #141. Public; the refresh token is the credential (send no Authorization header). Each refresh token works once: the answer "
                    + "carries the next one of the same session, whose end (refreshExpiresAt) does not move, so the user signs in again after 7 days. "
                    + "401 INVALID_REFRESH_TOKEN: unknown token, account disabled or locked (the session is ended), or a token already used or revoked: then the "
                    + "whole session is ended (a stolen token was replayed) and the newest token stops working too. 401 REFRESH_TOKEN_EXPIRED: the session ended.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "New token pair; response is not cacheable"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Missing refresh token or unknown field",
                content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "INVALID_REFRESH_TOKEN or REFRESH_TOKEN_EXPIRED",
                content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server error; no internal details",
                content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<LoginResponse>> refresh(@Valid @RequestBody RefreshTokenRequest request) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").header("Pragma", "no-cache")
                .body(ApiResponse.success("Token refreshed", auth.refresh(request)));
    }

    @PostMapping(value = "/logout", consumes = "application/json")
    @Operation(operationId = "logout", summary = "End the login session of a refresh token",
            description = "Issue #141. Public; the refresh token is the credential. Every refresh token of its session stops working. 204 also for an unknown or "
                    + "already ended token. The access token keeps working until it expires (at most JWT_EXPIRATION_SECONDS); the client drops it.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "204", description = "Session ended (or nothing to end)"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Missing refresh token or unknown field",
                content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server error; no internal details",
                content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<Void> logout(@Valid @RequestBody RefreshTokenRequest request) {
        auth.logout(request);
        return ResponseEntity.noContent().header("Cache-Control", "no-store").build();
    }

    @PreAuthorize(Permissions.IS_USER)
    @PostMapping(value = "/change-password", consumes = "application/json", produces = "application/json")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(operationId = "changePassword", summary = "Change the signed-in user's own password",
            description = "Issue #141. Any signed-in user (Admin or Staff). 400 fieldErrors: currentPassword (wrong; the session stays valid), "
                    + "confirmNewPassword (different from newPassword), newPassword (same as the current one, or against the policy: PASSWORD_MIN_LENGTH, default 12, "
                    + "to 72 UTF-8 bytes). Five wrong current passwords within 15 minutes: 429 TOO_MANY_ATTEMPTS until the window passes. On success every refresh "
                    + "token of the user is revoked, access tokens issued before the change are refused at once (401), and a new pair for this device is returned. "
                    + "Audited as PASSWORD_CHANGED, without password data.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Password changed; new token pair, not cacheable"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Validation failed (fieldErrors)",
                content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid/expired Bearer token or unavailable account",
                content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429", description = "TOO_MANY_ATTEMPTS (Retry-After header)",
                content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server error; no internal details",
                content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<LoginResponse>> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").header("Pragma", "no-cache")
                .body(ApiResponse.success("Password changed", auth.changePassword(request)));
    }

    @PreAuthorize(Permissions.IS_USER)
    @GetMapping(value = "/me", produces = "application/json")
    @SecurityRequirement(name = "bearerAuth")
    @Operation(operationId = "getCurrentUser", summary = "Get the signed-in user with their permissions",
            description = "Any signed-in user, no permission needed. Read from the database on every call, not from the JWT, so a role change shows on the "
                    + "next call. Permissions are sorted and distinct. A kiosk key is not a user (401).")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "The signed-in user; response is not cacheable"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid/expired Bearer token or unavailable account",
                content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server error; no internal details",
                content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<CurrentUserResponse>> me() {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success("Current user retrieved", auth.me()));
    }
}
