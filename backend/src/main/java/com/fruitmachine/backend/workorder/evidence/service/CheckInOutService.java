package com.fruitmachine.backend.workorder.evidence.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.media.service.ImageProcessor;
import com.fruitmachine.backend.media.service.MediaService;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.workorder.dto.CheckOutRequest;
import com.fruitmachine.backend.workorder.dto.WorkOrderResponse;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.evidence.enums.AttachmentPhase;
import com.fruitmachine.backend.workorder.service.WorkOrderService;
import jakarta.validation.Valid;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.multipart.MultipartFile;

/**
 * Issue #109: the assignee checks in at the machine and checks out when the work is done, each with a photo in the same request. The
 * photo is decoded before any lock; it is stored in the transaction that changes the work order, so neither exists without the other.
 */
@Service
@Validated
@RequiredArgsConstructor
public class CheckInOutService {
    public static final String CHECK_IN_PHOTO_REQUIRED = "CHECK_IN_PHOTO_REQUIRED";
    public static final String CHECK_OUT_PHOTO_REQUIRED = "CHECK_OUT_PHOTO_REQUIRED";
    private static final int NOTE_MAX = 500;

    private final WorkOrderService workOrders;
    private final EvidenceService evidence;
    private final MediaService media;

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    public WorkOrderResponse checkIn(UUID workOrderId, MultipartFile photo, String note) {
        String text = note == null || note.isBlank() ? null : note.strip();
        if (text != null && text.length() > NOTE_MAX) throw new BadRequestException("note is too long", Map.of("note", "at most " + NOTE_MAX + " characters"));
        return workOrders.checkIn(workOrderId, text, attach(photo, CHECK_IN_PHOTO_REQUIRED, AttachmentPhase.CHECK_IN));
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    public WorkOrderResponse checkOut(UUID workOrderId, MultipartFile photo, @Valid CheckOutRequest request) {
        var attach = attach(photo, CHECK_OUT_PHOTO_REQUIRED, AttachmentPhase.CHECK_OUT);
        if (request == null) throw new BadRequestException("The data part is required", Map.of("data", "JSON with resultNote"));
        return workOrders.checkOut(workOrderId, request, attach);
    }

    /** Validates the photo now; the returned step stores it for the locked work order and describes it for the history. */
    private Function<WorkOrder, ObjectNode> attach(MultipartFile photo, String missingCode, AttachmentPhase phase) {
        if (photo == null || photo.isEmpty())
            throw new BadRequestException(missingCode + ": send a photo taken at the machine (part photo)", Map.of("photo", missingCode));
        evidence.limitUploads();
        ImageProcessor.ProcessedImage image = media.prepare(photo, "photo");
        return order -> evidence.details(evidence.store(order, image, phase, null, null));
    }
}
