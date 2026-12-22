package com.fruitmachine.backend.machine.kiosk.controller;

import com.fruitmachine.backend.common.response.ApiErrorResponse;
import com.fruitmachine.backend.common.response.ApiResponse;
import com.fruitmachine.backend.machine.kiosk.dto.PairingCodeCreatedResponse;
import com.fruitmachine.backend.machine.kiosk.dto.PairingCodeResponse;
import com.fruitmachine.backend.machine.kiosk.service.KioskPairingService;
import com.fruitmachine.backend.security.permission.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping(produces = "application/json")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Kiosk Pairing", description = "Runtime kiosk provisioning (issue #78): an administrator creates a one-time pairing code, the kiosk "
        + "exchanges it for the machine's key. Codes are shown once, stored only as an HMAC and never logged.")
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid/expired Bearer token", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Missing KIOSK_PAIRING_MANAGE", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Machine or code not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server error; no internal details", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
})
public class KioskPairingCodeController {
    private final KioskPairingService pairing;

    @PostMapping("/api/v1/machines/{machineId}/kiosk-pairing-codes")
    @PreAuthorize(Permissions.HAS_KIOSK_PAIRING_MANAGE)
    @Operation(operationId = "createKioskPairingCode", summary = "Create a one-time pairing code for a machine",
            description = "KIOSK_PAIRING_MANAGE (ADMIN). 8 Crockford base32 characters shown once as XXXX-XXXX, valid KIOSK_PAIRING_TTL (default 10 min), "
                    + "single use; only its HMAC is stored. Replaces (cancels) the machine's previous open code. 409 MACHINE_INACTIVE. Audited without the code.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "The code (shown once)"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "MACHINE_INACTIVE", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<PairingCodeCreatedResponse>> create(@PathVariable @Parameter(description = "Machine UUID.") UUID machineId) {
        return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store")
                .body(ApiResponse.success("Pairing code created", pairing.create(machineId)));
    }

    @GetMapping("/api/v1/machines/{machineId}/kiosk-pairing-codes")
    @PreAuthorize(Permissions.HAS_KIOSK_PAIRING_MANAGE)
    @Operation(operationId = "listKioskPairingCodes", summary = "Pairing code history of a machine",
            description = "KIOSK_PAIRING_MANAGE. Newest first: status OPEN, USED, CANCELLED or EXPIRED, times and users; never the code.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "History")
    public ResponseEntity<ApiResponse<List<PairingCodeResponse>>> list(@PathVariable @Parameter(description = "Machine UUID.") UUID machineId) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success("Pairing codes retrieved", pairing.list(machineId)));
    }

    @PostMapping("/api/v1/machines/{machineId}/kiosk-pairing-codes/{id}/cancel")
    @PreAuthorize(Permissions.HAS_KIOSK_PAIRING_MANAGE)
    @Operation(operationId = "cancelKioskPairingCode", summary = "Cancel an open pairing code",
            description = "KIOSK_PAIRING_MANAGE. 409 PAIRING_CODE_CLOSED when already used or cancelled. Audited.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "The cancelled code"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "PAIRING_CODE_CLOSED", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<PairingCodeResponse>> cancel(@PathVariable @Parameter(description = "Machine UUID.") UUID machineId,
            @PathVariable @Parameter(description = "Pairing code UUID.") UUID id) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success("Pairing code cancelled", pairing.cancel(machineId, id)));
    }
}
