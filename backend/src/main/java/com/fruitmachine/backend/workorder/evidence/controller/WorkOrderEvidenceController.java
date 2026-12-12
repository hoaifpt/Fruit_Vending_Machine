package com.fruitmachine.backend.workorder.evidence.controller;

import com.fruitmachine.backend.workorder.evidence.dto.WorkOrderAttachmentPageResponse;
import com.fruitmachine.backend.common.response.ApiErrorResponse;
import com.fruitmachine.backend.common.response.ApiResponse;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.workorder.controller.WorkOrderController;
import com.fruitmachine.backend.workorder.dto.WorkOrderResponse;
import com.fruitmachine.backend.workorder.evidence.dto.CheckChecklistItemRequest;
import com.fruitmachine.backend.workorder.evidence.dto.ReplaceChecklistRequest;
import com.fruitmachine.backend.workorder.evidence.dto.WorkOrderAttachmentResponse;
import com.fruitmachine.backend.workorder.evidence.dto.WorkOrderReviewResponse;
import com.fruitmachine.backend.workorder.evidence.enums.AttachmentPhase;
import com.fruitmachine.backend.workorder.evidence.service.ChecklistService;
import com.fruitmachine.backend.workorder.evidence.service.EvidenceService;
import com.fruitmachine.backend.workorder.evidence.service.WorkOrderReviewService;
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
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/** Issue #82: photo evidence, checklists and the review view of work orders. */
@RestController
@RequestMapping(value = "/api/v1/work-orders/{id}", produces = "application/json")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
@Tag(name = WorkOrderController.TAG, description = WorkOrderController.TAG_DESCRIPTION)
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Malformed UUID, invalid body, image or form field", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid/expired Bearer token or unavailable account; kiosk keys are not accepted", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Authenticated account lacks the WORK_ORDER_* permission of the operation", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Work order, attachment or checklist item not found, or the work order is assigned to someone else", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server error; no internal details", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
})
public class WorkOrderEvidenceController {
    private final EvidenceService evidence;
    private final ChecklistService checklists;
    private final WorkOrderReviewService reviews;

    @PostMapping(value = "/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    @Operation(operationId = "uploadWorkOrderAttachment", summary = "Attach a photo to a work order",
            description = "WORK_ORDER_EXECUTE, assignee (or Admin), work order IN_PROGRESS (409 WORK_ORDER_NOT_IN_PROGRESS). multipart/form-data: `file` (JPEG or "
                    + "PNG by content, at most 10 MB and 25 megapixels), `phase` (AT_MACHINE = the machine with its code sticker / screen, taken on site; "
                    + "BEFORE; AFTER; CHECKLIST with `checklistItemId`), optional `caption` (at most 300 characters). The photo goes through the media pipeline "
                    + "(orientation applied, EXIF / GPS removed, resized, thumbnail) into the private container; the EXIF capture time is kept for the "
                    + "reviewer. At most 15 photos per work order (409 EVIDENCE_LIMIT_REACHED), 30 uploads per user per minute (429). Phone camera: "
                    + "<input type=\"file\" accept=\"image/*\" capture=\"environment\">.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Attachment with signed url / thumbnailUrl and flags"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "WORK_ORDER_NOT_IN_PROGRESS or EVIDENCE_LIMIT_REACHED", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "413", description = "Request larger than the upload limit", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429", description = "More than 30 uploads in a minute; Retry-After says when to retry", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "MEDIA_STORAGE_UNAVAILABLE: blob storage unreachable; nothing changed", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderAttachmentResponse>> upload(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @RequestPart("file") @Parameter(description = "JPEG or PNG photo, at most 10 MB.") MultipartFile file,
            @RequestParam("phase") @Parameter(description = "AT_MACHINE, BEFORE, AFTER or CHECKLIST.") AttachmentPhase phase,
            @RequestParam(value = "checklistItemId", required = false) @Parameter(description = "Checklist item of this work order; phase CHECKLIST only.") UUID checklistItemId,
            @RequestParam(value = "caption", required = false) @Parameter(description = "At most 300 characters.") String caption) {
        return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store")
                .body(ApiResponse.success("Attachment added", evidence.upload(id, file, phase, checklistItemId, caption)));
    }

    @GetMapping("/attachments")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_READ_ASSIGNED)
    @Operation(operationId = "listWorkOrderAttachments", summary = "List the photos of a work order",
            description = "WORK_ORDER_READ_ASSIGNED (own work orders) or WORK_ORDER_READ_ALL. Photos not removed. Issue #107: paginated, default page 0, size 20 (maximum 100), uploadedAt,asc. url / thumbnailUrl are signed "
                    + "read-only links valid for a few minutes (MEDIA_SIGNED_URL_TTL, 5 min): list again for fresh ones. flags: CAPTURE_TIME_MISSING, "
                    + "CAPTURE_TIME_MISMATCH (EXIF time more than 30 min from the upload), DUPLICATE_PHOTO (same image on another work order).")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Attachment page")
    })
    public ResponseEntity<ApiResponse<WorkOrderAttachmentPageResponse>> list(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page index.") int page,
            @RequestParam(defaultValue = "20") @Parameter(description = "Page size, 1 to 100.") int size,
            @RequestParam(defaultValue = "uploadedAt,asc") @Parameter(description = "One approved field: uploadedAt, phase; optional asc/desc, asc when omitted.") String sort) {
        return ok("Attachments retrieved", evidence.list(id, page, size, sort));
    }

    @DeleteMapping("/attachments/{attachmentId}")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    @Operation(operationId = "deleteWorkOrderAttachment", summary = "Remove a photo",
            description = "WORK_ORDER_EXECUTE, only the uploader (403 otherwise), work order IN_PROGRESS (409 WORK_ORDER_NOT_IN_PROGRESS). Soft delete: the "
                    + "photo no longer counts and is no longer listed, but stays stored for the audit trail. Removing it again changes nothing.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "204", description = "Removed"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "WORK_ORDER_NOT_IN_PROGRESS", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<Void> delete(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @PathVariable @Parameter(description = "Attachment UUID.") UUID attachmentId) {
        evidence.delete(id, attachmentId);
        return ResponseEntity.noContent().header("Cache-Control", "no-store").build();
    }

    @PutMapping(value = "/checklist", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    @Operation(operationId = "replaceWorkOrderChecklist", summary = "Set the checklist of a work order",
            description = "WORK_ORDER_MANAGE, work order OPEN or ASSIGNED (409 INVALID_WORK_ORDER_TRANSITION), current version (409 STALE_VERSION). Replaces "
                    + "the whole checklist: 0..30 items in order (label, required default true, photoRequired default false). Work orders of a "
                    + "maintenance plan start with the plan's template; RESTOCK work orders have none by default (their lines are the checklist).")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Work order with the new checklist"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Not OPEN / ASSIGNED, or stale version", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderResponse>> replaceChecklist(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @RequestBody ReplaceChecklistRequest request) {
        return ok("Checklist updated", checklists.replace(id, request));
    }

    @PostMapping(value = "/checklist/{itemId}/check", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    @Operation(operationId = "checkWorkOrderChecklistItem", summary = "Tick or untick a checklist item",
            description = "WORK_ORDER_EXECUTE, assignee (or Admin), work order IN_PROGRESS (409 WORK_ORDER_NOT_IN_PROGRESS). `checked` true ticks (who and when "
                    + "are recorded), false unticks; optional note. Unticking is allowed until the submission.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Work order with the checklist"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "WORK_ORDER_NOT_IN_PROGRESS", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<WorkOrderResponse>> check(@PathVariable @Parameter(description = "Work order UUID.") UUID id,
            @PathVariable @Parameter(description = "Checklist item UUID.") UUID itemId, @RequestBody CheckChecklistItemRequest request) {
        return ok("Checklist item updated", checklists.check(id, itemId, request));
    }

    @GetMapping("/review")
    @PreAuthorize(Permissions.HAS_WORK_ORDER_REVIEW)
    @Operation(operationId = "getWorkOrderReview", summary = "Review view of a work order",
            description = "WORK_ORDER_REVIEW (ADMIN). The work order (result note, linked alerts in their current state, restock summary, checklist), the "
                    + "checklist with its photos, the photos grouped by phase (signed URLs and flags), the evidence rules not met now, what the machine "
                    + "reported from the first start to the submission (maintenance commands incl. refill gate, machine events) and earlier rejections. "
                    + "Any status. Pending reviews: GET /api/v1/work-orders?status=PENDING_REVIEW.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Review view")
    })
    public ResponseEntity<ApiResponse<WorkOrderReviewResponse>> review(@PathVariable @Parameter(description = "Work order UUID.") UUID id) {
        return ok("Work order review retrieved", reviews.review(id));
    }

    private static <T> ResponseEntity<ApiResponse<T>> ok(String message, T data) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success(message, data));
    }
}
