package com.fruitmachine.backend.machine.mqttaccount.controller;

import com.fruitmachine.backend.common.response.ApiErrorResponse;
import com.fruitmachine.backend.common.response.ApiResponse;
import com.fruitmachine.backend.machine.mqttaccount.dto.MqttAccountPasswordRequest;
import com.fruitmachine.backend.machine.mqttaccount.dto.MqttAccountResponse;
import com.fruitmachine.backend.machine.mqttaccount.dto.MqttAccountSecretResponse;
import com.fruitmachine.backend.machine.mqttaccount.service.MqttAccountService;
import com.fruitmachine.backend.security.permission.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/machines/{machineId}/mqtt-account", produces = "application/json")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Machine MQTT Account", description = "The machine's account on the MQTT broker (username = machine code). An administrator creates it here and types the "
        + "code and password in the machine's staff portal. The broker stores the account; the password is shown once and never stored, logged or audited by the backend.")
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Invalid machine UUID or body", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid/expired Bearer token", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Missing MACHINE_WRITE", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Machine not found, or MQTT_ACCOUNT_NOT_FOUND", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server error; no internal details", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "MQTT_ACCOUNTS_UNAVAILABLE: the broker does not answer, or its Dynamic Security plugin or MQTT is off. After a timeout read the account before retrying", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
})
public class MqttAccountController {
    private final MqttAccountService accounts;

    @GetMapping
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    @Operation(operationId = "getMachineMqttAccount", summary = "Whether the machine has a broker account",
            description = "MACHINE_WRITE (ADMIN). Asks the broker; accounts created on the server with add-user are listed too. exists = false when there is none.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "The account as the broker has it")
    public ResponseEntity<ApiResponse<MqttAccountResponse>> get(@PathVariable @Parameter(description = "Machine UUID.") UUID machineId) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success("MQTT account retrieved", accounts.get(machineId)));
    }

    @PostMapping
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    @Operation(operationId = "createMachineMqttAccount", summary = "Create the machine's broker account",
            description = "MACHINE_WRITE (ADMIN). Usable at once, without a broker restart; the account only reaches the machine's own topics. Without a body the password is generated. "
                    + "The password is in this response only. 409 MQTT_ACCOUNT_EXISTS (reset the password instead) or MACHINE_CODE_NOT_USABLE. Audited without the password.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "The account with its password (shown once)"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "MQTT_ACCOUNT_EXISTS or MACHINE_CODE_NOT_USABLE", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<MqttAccountSecretResponse>> create(@PathVariable @Parameter(description = "Machine UUID.") UUID machineId,
            @Valid @RequestBody(required = false) MqttAccountPasswordRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store")
                .body(ApiResponse.success("MQTT account created", accounts.create(machineId, request == null ? null : request.password())));
    }

    @PostMapping("/reset-password")
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    @Operation(operationId = "resetMachineMqttPassword", summary = "Set a new broker password",
            description = "MACHINE_WRITE (ADMIN). The old password stops working at once and the machine is disconnected: it stays OFFLINE until the new password is typed in its staff "
                    + "portal. Without a body the password is generated. 404 MQTT_ACCOUNT_NOT_FOUND. Audited without the password.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "The account with its new password (shown once)")
    public ResponseEntity<ApiResponse<MqttAccountSecretResponse>> resetPassword(@PathVariable @Parameter(description = "Machine UUID.") UUID machineId,
            @Valid @RequestBody(required = false) MqttAccountPasswordRequest request) {
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(ApiResponse.success("MQTT password reset", accounts.resetPassword(machineId, request == null ? null : request.password())));
    }

    @DeleteMapping
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    @Operation(operationId = "deleteMachineMqttAccount", summary = "Remove the machine's broker account",
            description = "MACHINE_WRITE (ADMIN). The machine is disconnected at once and cannot connect any more. 404 MQTT_ACCOUNT_NOT_FOUND. Audited.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "The machine without an account (exists = false)")
    public ResponseEntity<ApiResponse<MqttAccountResponse>> delete(@PathVariable @Parameter(description = "Machine UUID.") UUID machineId) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success("MQTT account deleted", accounts.delete(machineId)));
    }
}
