package com.fruitmachine.backend.user.controller;

import java.util.List;
import com.fruitmachine.backend.common.response.ApiErrorResponse;
import com.fruitmachine.backend.common.response.ApiResponse;
import com.fruitmachine.backend.user.dto.*;
import com.fruitmachine.backend.user.enums.RoleName;
import com.fruitmachine.backend.user.enums.UserStatus;
import com.fruitmachine.backend.user.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import com.fruitmachine.backend.security.permission.Permissions;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(value = "/api/v1/users", produces = "application/json")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Users", description = "Management accounts. Every operation requires an ACTIVE ADMIN; STAFF receives 403.")
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Invalid parameters, validation failure or malformed/unknown JSON fields",
            content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid/expired Bearer token or unavailable account",
            content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Authenticated account lacks ADMIN access",
            content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server/configuration error; no internal details",
            content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
})
public class UserController {
    private final UserService users;
    private final com.fruitmachine.backend.auth.service.PasswordResetService passwordResets;

    @PreAuthorize(Permissions.HAS_USER_READ)
    @GetMapping
    @Operation(operationId = "listUsers", summary = "List management users",
            description = "ADMIN only. Database pagination with optional combined status/role filters. Stable order: createdAt descending, UUID ascending. "
                    + "Default page 0, size 20; maximum size 100. Returns all account types without credentials. Out-of-range pages are empty.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Paginated safe account profiles")
    public ResponseEntity<ApiResponse<UserPageResponse>> list(
            @RequestParam(defaultValue = "0") @Min(0) @Parameter(description = "Zero-based page index.") int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) @Parameter(description = "Page size, 1 to 100.") int size,
            @RequestParam(required = false) @Parameter(description = "Optional account status filter.") UserStatus status,
            @RequestParam(required = false) @Parameter(description = "Optional ADMIN or STAFF membership filter; roles remain independent.") RoleName role) {
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(ApiResponse.success("Users retrieved", users.listUsers(page, size, status, role)));
    }

    @GetMapping("/options")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE_OR_USER_READ)
    @Operation(operationId = "listUserOptions", summary = "Search users for a select box",
            description = "WORK_ORDER_MANAGE or USER_READ. Issue #107: at most 20 users whose name or email contains q, by name. Only ACTIVE ones unless includeInactive=true; role=STAFF keeps Staff who can be assigned work orders.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "At most 20 choices")
    public ResponseEntity<ApiResponse<List<UserOptionResponse>>> options(
            @RequestParam(required = false) @Parameter(description = "Only users with this role.") RoleName role,
            @RequestParam(required = false) @Parameter(description = "Case-insensitive literal substring; empty: the first 20. Maximum 200 characters.") String q,
            @RequestParam(defaultValue = "false") @Parameter(description = "true: also INACTIVE and LOCKED accounts (edit forms).") boolean includeInactive) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success("Options retrieved", users.options(role, q, includeInactive)));
    }

    @PreAuthorize(Permissions.HAS_USER_READ)
    @GetMapping("/{id}")
    @Operation(operationId = "getUser", summary = "Get management user details", description = "ADMIN only. Returns a safe profile and current roles for the account UUID.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Safe account profile"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "User not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<UserResponse>> get(@PathVariable @Parameter(description = "Account UUID.") UUID id) {
        return success("User retrieved", users.getUser(id));
    }

    @PreAuthorize(Permissions.HAS_USER_WRITE)
    @PostMapping(consumes = "application/json")
    @Operation(operationId = "createStaff", summary = "Create an operational STAFF account",
            description = "ADMIN only. Atomically creates an ACTIVE account with the existing STAFF role and BCrypt password. "
                    + "Email is stripped/lowercased, unique across all accounts. Password uses shared PASSWORD_MIN_LENGTH (default 12 code points), maximum 72 UTF-8 bytes. "
                    + "Only email, password, fullName and optional phone are accepted. Role/status/id/timestamp fields are rejected. A missing STAFF role returns safe 500.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "ACTIVE STAFF created; Location points to the new account"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Email already exists or concurrent database uniqueness conflict", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<UserResponse>> create(@Valid @RequestBody CreateUserRequest request) {
        var user = users.createStaff(request);
        return ResponseEntity.created(URI.create("/api/v1/users/" + user.id())).header("Cache-Control", "no-store")
                .body(ApiResponse.success("STAFF account created", user));
    }

    @PreAuthorize(Permissions.HAS_USER_WRITE)
    @PutMapping(value = "/{id}", consumes = "application/json")
    @Operation(operationId = "updateUser", summary = "Update management user profile",
            description = "ADMIN only. Replaces fullName and phone. Omitted/null phone clears it. Email, password, roles, status and persistence fields are rejected. "
                    + "Account identity, membership and history are preserved.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Updated safe account profile"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "User not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<UserResponse>> update(@PathVariable @Parameter(description = "Account UUID.") UUID id,
            @Valid @RequestBody UpdateUserRequest request) {
        return success("User updated", users.updateUser(id, request));
    }

    @PreAuthorize(Permissions.HAS_USER_WRITE)
    @PatchMapping(value = "/{id}/status", consumes = "application/json")
    @Operation(operationId = "updateUserStatus", summary = "Change management user status",
            description = "ADMIN only. Sets ACTIVE, INACTIVE or LOCKED, preserving the account and its roles/history. "
                    + "INACTIVE/LOCKED immediately prevents login and reuse of issued JWTs. Self-disable/lock and disabling/locking the last ACTIVE ADMIN return 409. "
                    + "Status decisions are serialized and the acting ADMIN is rechecked after obtaining the lock; a concurrently disabled actor receives 403. Same-status requests are idempotent.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Safe profile with current status"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "User not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Self-lockout or last ACTIVE ADMIN conflict", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<UserResponse>> status(@PathVariable @Parameter(description = "Account UUID.") UUID id,
            @Valid @RequestBody UpdateUserStatusRequest request) {
        return success("User status updated", users.updateStatus(id, request));
    }

    @PreAuthorize(Permissions.HAS_USER_WRITE)
    @PostMapping(value = "/{id}/reset-password", consumes = "application/json")
    @Operation(operationId = "resetUserPassword", summary = "Reset another user's password",
            description = "Issue #160, ADMIN only (USER_WRITE). Both methods end every session of the user (refresh tokens revoked, reason PASSWORD_RESET), "
                    + "invalidate the user's open reset links, clear the failed-login limit of the email and write the audit action USER_PASSWORD_RESET "
                    + "(method only). EMAIL: a reset link valid 24 hours is emailed (\"Quản trị viên đã yêu cầu đặt lại mật khẩu\"); the password is "
                    + "unchanged until the link is used; 202 { method, expiresAt }; 409 MAIL_NOT_CONFIGURED when the server cannot send email. TEMPORARY: a "
                    + "16-character password (letters and digits without look-alikes) is set and returned once in temporaryPassword (never stored in clear, "
                    + "never logged); the user must change it at the next login (mustChangePassword, 403 PASSWORD_CHANGE_REQUIRED elsewhere); 200. "
                    + "Own account: 400 SELF_PASSWORD_RESET (use change password). INACTIVE user: 409 USER_INACTIVE; a LOCKED user stays LOCKED.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "TEMPORARY: the new password, shown once"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "202", description = "EMAIL: the link was sent"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "SELF_PASSWORD_RESET or validation", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "User not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "USER_INACTIVE or MAIL_NOT_CONFIGURED", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<com.fruitmachine.backend.auth.dto.AdminPasswordResetResponse>> resetPassword(
            @PathVariable @Parameter(description = "Account UUID.") UUID id, @Valid @RequestBody com.fruitmachine.backend.auth.dto.AdminPasswordResetRequest request) {
        var result = passwordResets.adminReset(id, request);
        var status = result.method() == com.fruitmachine.backend.auth.dto.AdminPasswordResetRequest.Method.EMAIL
                ? org.springframework.http.HttpStatus.ACCEPTED : org.springframework.http.HttpStatus.OK;
        return ResponseEntity.status(status).header("Cache-Control", "no-store").body(ApiResponse.success("Password reset", result));
    }

    private ResponseEntity<ApiResponse<UserResponse>> success(String message, UserResponse user) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success(message, user));
    }
}
