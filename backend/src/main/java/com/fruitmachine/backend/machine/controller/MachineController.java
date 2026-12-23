package com.fruitmachine.backend.machine.controller;

import java.util.List;
import com.fruitmachine.backend.common.response.ApiErrorResponse;
import com.fruitmachine.backend.common.response.ApiResponse;
import com.fruitmachine.backend.machine.dto.*;
import com.fruitmachine.backend.machine.enums.MachineConnectivity;
import com.fruitmachine.backend.machine.enums.MachineStatus;
import com.fruitmachine.backend.machine.service.MachineService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.net.URI;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import com.fruitmachine.backend.security.permission.Permissions;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(value = "/api/v1/machines", produces = "application/json")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Machines", description = "Machine management. ACTIVE ADMIN/STAFF can read; ADMIN only can write. No public kiosk API.")
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Invalid parameters, validation failure or malformed/unknown JSON fields", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid/expired Bearer token or unavailable account", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Authenticated account lacks the required role", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server error; no internal details", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
})
public class MachineController {
    private final MachineService machines;

    @GetMapping
    @PreAuthorize(Permissions.HAS_MACHINE_READ)
    @Operation(operationId = "listMachines", summary = "List/search machines",
            description = "ADMIN or STAFF. Database pagination with combined optional status, connectivity and case-insensitive literal substring search on code/name/location. "
                    + "Default page 0, size 20; maximum size 100. One sort field/direction using Spring conventions, default createdAt,desc; UUID ascending tie-break. "
                    + "All three statuses are visible by default; out-of-range pages are empty.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Paginated machines")
    public ResponseEntity<ApiResponse<MachinePageResponse>> list(
            @RequestParam(defaultValue = "0") @Min(0) @Parameter(description = "Zero-based page index.") int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) @Parameter(description = "Page size, 1 to 100.") int size,
            @RequestParam(required = false) @Parameter(description = "Optional ACTIVE, INACTIVE or MAINTENANCE filter.") MachineStatus status,
            @RequestParam(required = false) @Parameter(description = "Optional ONLINE, WARNING, OFFLINE or NEVER_SEEN filter, evaluated in SQL with the same rules as the connectivity field.") MachineConnectivity connectivity,
            @RequestParam(required = false) @Size(max = 200) @Parameter(description = "Optional literal substring of code/name/location, case-insensitive, stripped; blank means no filter. Maximum 200 characters.") String search,
            @RequestParam(defaultValue = "createdAt,desc") @Parameter(description = "One approved field: id, code, name, location, status, createdAt, updatedAt; optional asc/desc (asc when omitted). Example name,asc.") String sort) {
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(ApiResponse.success("Machines retrieved", machines.listMachines(page, size, status, connectivity, search, sort)));
    }

    @GetMapping("/options")
    @PreAuthorize(Permissions.HAS_MACHINE_READ)
    @Operation(operationId = "listMachineOptions", summary = "Search machines for a select box",
            description = "MACHINE_READ. Issue #107: at most 20 machines whose code or name contains q, by name. INACTIVE machines only with includeInactive=true; machines in MAINTENANCE are included.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "At most 20 choices")
    public ResponseEntity<ApiResponse<List<MachineOptionResponse>>> options(
            @RequestParam(required = false) @Parameter(description = "Case-insensitive literal substring; empty: the first 20. Maximum 200 characters.") String q,
            @RequestParam(defaultValue = "false") @Parameter(description = "true: also INACTIVE ones (edit forms).") boolean includeInactive) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success("Options retrieved", machines.options(q, includeInactive)));
    }

    @GetMapping("/{id}")
    @PreAuthorize(Permissions.HAS_MACHINE_READ)
    @Operation(operationId = "getMachine", summary = "Get machine details",
            description = "ADMIN or STAFF. Returns machine configuration fields for an existing UUID, including INACTIVE machines; no slot/inventory/sensor collections.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Machine configuration"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Machine not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<MachineResponse>> get(@PathVariable @Parameter(description = "Machine UUID.") UUID id) {
        return success("Machine retrieved", machines.getMachine(id));
    }

    @PostMapping(consumes = "application/json")
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    @Operation(operationId = "createMachine", summary = "Register machine",
            description = "ADMIN only. Creates INACTIVE machine with null lastSeenAt. code (issue #195, optional): omitted or null: generated, FV-yyMMdd-XXXX; sent: stripped, uppercased, 1 to 32 of A-Z 0-9 _ -. "
                    + "Only code/name/location/minTemperature/maxTemperature/slotCount/slotCapacity are accepted. Status/id/lastSeenAt/timestamps/other slot fields are rejected. "
                    + "slotCount (1 to 26, optional): that many empty columns A, B, C... are created together with the machine, each with slotCapacity (default 6). "
                    + "slotCapacity alone: A and B. Neither: no column. Columns beyond supportedColumns (2 until the machine reports more) are INACTIVE. Read them with GET /machines/{id}/slots. "
                    + "Temperature bounds -100 to 100 Celsius; minimum strictly below maximum; at most two decimal places, never rounded. Database UNIQUE protects concurrent creates.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "INACTIVE machine created; Location points to the machine"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "code already exists or concurrent database uniqueness conflict", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<MachineResponse>> create(@Valid @RequestBody CreateMachineRequest request) {
        var machine = machines.createMachine(request);
        return ResponseEntity.created(URI.create("/api/v1/machines/" + machine.id())).header("Cache-Control", "no-store")
                .body(ApiResponse.success("Machine created", machine));
    }

    @PutMapping(value = "/{id}", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    @Operation(operationId = "updateMachine", summary = "Replace machine configuration",
            description = "ADMIN only. Replaces required name/location and four environmental thresholds. Minimum must be strictly below maximum; schema bounds and two decimal places enforced. "
                    + "lowStockThreshold (issue #110) is part of the replacement: omitted or null clears it. code/status/id/lastSeenAt/timestamps are rejected. Preserves slots, sensor history and all related records.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Updated machine configuration"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Machine not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<MachineResponse>> update(@PathVariable @Parameter(description = "Machine UUID.") UUID id,
            @Valid @RequestBody UpdateMachineRequest request) {
        return success("Machine updated", machines.updateMachine(id, request));
    }

    @PatchMapping(value = "/{id}/status", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    @Operation(operationId = "updateMachineStatus", summary = "Change administrative machine status",
            description = "ADMIN only. Sets ACTIVE, INACTIVE or MAINTENANCE, preserving identity and all related history. INACTIVE disables future operational use, not deletion. "
                    + "Same-status requests are idempotent. No slot/inventory/IoT changes or hard deletion. Activating: 409 WORK_ORDER_IN_PROGRESS while a work "
                    + "order of the machine is IN_PROGRESS; 409 GATES_OPEN while a gate of the machine is open (issue #118).")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Machine with current administrative status"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "WORK_ORDER_IN_PROGRESS or GATES_OPEN (code at the start of the message)", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Machine not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<MachineResponse>> status(@PathVariable @Parameter(description = "Machine UUID.") UUID id,
            @Valid @RequestBody UpdateMachineStatusRequest request) {
        return success("Machine status updated", machines.updateStatus(id, request));
    }

    @PutMapping(value = "/{id}/image", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    @Operation(operationId = "uploadMachineImage", summary = "Upload or replace the machine image",
            description = "ADMIN only. Issue #80, multipart/form-data with one part `file`: JPEG or PNG by content (declared type and file name are ignored), "
                    + "at most 10 MB and 25 megapixels. The EXIF orientation is applied, metadata (EXIF, GPS) removed, the image resized to at most 1600 px "
                    + "with a 400 px thumbnail and stored in the public catalog container under a new immutable name (cached for a year). "
                    + "The previous image is soft-deleted (blobs removed after 7 days). Audited as MACHINE_IMAGE_UPDATED.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Machine with imageUrl and thumbnailUrl of the new image"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Machine not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "413", description = "Request larger than the upload limit", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "MEDIA_STORAGE_UNAVAILABLE: blob storage unreachable; nothing changed", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<MachineResponse>> uploadImage(@PathVariable @Parameter(description = "Machine UUID.") UUID id,
            @RequestPart("file") @Parameter(description = "JPEG or PNG image, at most 10 MB.") org.springframework.web.multipart.MultipartFile file,
            @org.springframework.web.bind.annotation.RequestParam(required = false) @Parameter(description = "Issue #166: version from the last read (query or form field); stale -> 409 STALE_VERSION. Omitted: no check.") Long version) {
        return success("Machine image updated", machines.replaceImage(id, file, version));
    }

    @DeleteMapping("/{id}/image")
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    @Operation(operationId = "deleteMachineImage", summary = "Remove the machine image",
            description = "ADMIN only. Issue #80: removes the uploaded image (soft delete, blobs removed after 7 days); audited as MACHINE_IMAGE_REMOVED. "
                    + "Idempotent: without an uploaded image nothing changes.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Machine without the uploaded image"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Machine not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<MachineResponse>> deleteImage(@PathVariable @Parameter(description = "Machine UUID.") UUID id,
            @org.springframework.web.bind.annotation.RequestParam(required = false) @Parameter(description = "Issue #166: version from the last read (query or form field); stale -> 409 STALE_VERSION. Omitted: no check.") Long version) {
        return success("Machine image removed", machines.removeImage(id, version));
    }

    private ResponseEntity<ApiResponse<MachineResponse>> success(String message, MachineResponse machine) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success(message, machine));
    }
}
