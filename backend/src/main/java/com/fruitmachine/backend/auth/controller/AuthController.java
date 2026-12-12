package com.fruitmachine.backend.auth.controller;

import com.fruitmachine.backend.auth.dto.CurrentUserResponse;
import com.fruitmachine.backend.auth.dto.LoginRequest;
import com.fruitmachine.backend.auth.dto.LoginResponse;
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
        + "permission, STAFF a fixed field set; both are set by migrations (issue #104).")
public class AuthController {
    private final AuthService auth;

    @PostMapping(value = "/login", consumes = "application/json", produces = "application/json")
    @Operation(operationId = "login", summary = "Login using email and password",
            description = "Public endpoint. Only ACTIVE accounts may login. Returns a stateless access token; no refresh token. "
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
