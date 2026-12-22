package com.fruitmachine.backend.inventory.controller;

import com.fruitmachine.backend.common.response.ApiErrorResponse;
import com.fruitmachine.backend.common.response.ApiResponse;
import com.fruitmachine.backend.inventory.dto.InventorySettingsResponse;
import com.fruitmachine.backend.inventory.dto.UpdateInventorySettingsRequest;
import com.fruitmachine.backend.inventory.service.InventorySettingsService;
import com.fruitmachine.backend.security.permission.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(value = "/api/v1/inventory-settings", produces = "application/json")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
@Tag(name = InventorySettingsController.TAG, description = InventorySettingsController.TAG_DESCRIPTION)
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid/expired Bearer token or unavailable account; kiosk keys are not accepted", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Authenticated account lacks INVENTORY_READ / MACHINE_WRITE", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server error; no internal details", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
})
public class InventorySettingsController {
    public static final String TAG = "Inventory Settings";
    public static final String TAG_DESCRIPTION = "System default of the low-stock threshold (issue #110). A slot is low when its sellable bowls are at most its "
            + "effective threshold: the slot's own, else the machine's, else this default. Used alike by the LOW_STOCK alert, restock suggestions, the "
            + "dashboard and the stock map. INVENTORY_READ (ADMIN, STAFF) views, MACHINE_WRITE (ADMIN) changes.";

    private final InventorySettingsService service;

    @GetMapping
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    @Operation(operationId = "getInventorySettings", summary = "Get the inventory settings", description = "INVENTORY_READ. Current settings with their version.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Current settings")
    public ResponseEntity<ApiResponse<InventorySettingsResponse>> get() {
        return ok("Inventory settings retrieved", service.get());
    }

    @PutMapping(consumes = "application/json")
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    @Operation(operationId = "updateInventorySettings", summary = "Change the inventory settings",
            description = "MACHINE_WRITE. Replaces the settings when version matches the stored one; otherwise 409. Same value: 200, version unchanged, no audit "
                    + "row. A change writes one audit_logs row INVENTORY_SETTINGS_UPDATED; alerts follow at the next health check.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Settings after the change"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Missing field, threshold outside 0..100 or not an integer, unknown field, malformed JSON", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Stale version: changed by someone else", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<InventorySettingsResponse>> update(@RequestBody UpdateInventorySettingsRequest request) {
        return ok("Inventory settings updated", service.update(request));
    }

    private static <T> ResponseEntity<ApiResponse<T>> ok(String message, T data) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success(message, data));
    }
}
