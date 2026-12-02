package com.fruitmachine.backend.machine.kiosk.controller;

import com.fruitmachine.backend.common.response.ApiErrorResponse;
import com.fruitmachine.backend.common.response.ApiResponse;
import com.fruitmachine.backend.customerreport.ratelimit.ClientIpResolver;
import com.fruitmachine.backend.machine.kiosk.dto.KioskPairingRequest;
import com.fruitmachine.backend.machine.kiosk.dto.KioskPairingResponse;
import com.fruitmachine.backend.machine.kiosk.service.KioskPairingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@SecurityRequirements
@Tag(name = "Kiosk Pairing", description = "Runtime kiosk provisioning (issue #78): an administrator creates a one-time pairing code, the kiosk "
        + "exchanges it for the machine's key. Codes are shown once, stored only as an HMAC and never logged.")
public class PublicKioskPairingController {
    private final KioskPairingService pairing;
    private final ClientIpResolver clients;

    @PostMapping(path = "/api/v1/public/kiosk-pairings", consumes = "application/json", produces = "application/json")
    @Operation(operationId = "pairKiosk", summary = "Exchange a pairing code for the machine's kiosk key",
            description = "Public (no credential). The code is normalised (case, spaces, dashes, O as 0, I/L as 1). On success the machine's previous key is "
                    + "revoked and a new key (issuedVia PAIRING) is returned once: store it on the device and send it as X-Kiosk-Key. Unknown, used, cancelled "
                    + "and expired codes and INACTIVE machines all give the same 400 INVALID_PAIRING_CODE. 5 attempts per minute per address; while 30 "
                    + "attempts failed in 10 minutes every attempt is 429. Unknown fields are 400.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Paired: the key (shown once)"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "INVALID_PAIRING_CODE or invalid body", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429", description = "Too many attempts; see Retry-After", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server error; no internal details", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<KioskPairingResponse>> pair(@RequestBody KioskPairingRequest request, HttpServletRequest http) {
        return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store")
                .body(ApiResponse.success("Kiosk paired", pairing.pair(request, clients.resolve(http))));
    }
}
