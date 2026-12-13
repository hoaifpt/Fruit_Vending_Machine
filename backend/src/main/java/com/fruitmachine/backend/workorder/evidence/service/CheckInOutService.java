package com.fruitmachine.backend.workorder.evidence.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.media.service.ImageProcessor;
import com.fruitmachine.backend.media.service.MediaService;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.workorder.dto.CheckOutRequest;
import com.fruitmachine.backend.workorder.dto.LineVariance;
import com.fruitmachine.backend.workorder.dto.WorkOrderResponse;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.evidence.config.EvidenceProperties;
import com.fruitmachine.backend.workorder.evidence.enums.AttachmentPhase;
import com.fruitmachine.backend.workorder.evidence.repository.WorkOrderAttachmentRepository;
import com.fruitmachine.backend.workorder.service.WorkOrderService;
import jakarta.validation.Validator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.multipart.MultipartFile;

/**
 * Issue #109: the assignee checks in at the machine and checks out when the work is done, with photos in the same request. The photos are
 * decoded before any lock; they are stored in the transaction that changes the work order, so neither exists without the other.
 * Issue #124: the check-out takes the form the frontend sends (photos, note, version, resolveLinkedAlerts, lineVariances as a JSON string).
 */
@Service
@Validated
@RequiredArgsConstructor
public class CheckInOutService {
    public static final String CHECK_IN_PHOTO_REQUIRED = "CHECK_IN_PHOTO_REQUIRED";
    public static final String CHECK_OUT_PHOTO_REQUIRED = "CHECK_OUT_PHOTO_REQUIRED";
    public static final int CHECK_OUT_PHOTOS_MAX = 5;
    private static final int NOTE_MAX = 500;
    private static final TypeReference<List<LineVariance>> VARIANCES = new TypeReference<>() { };

    private final WorkOrderService workOrders;
    private final EvidenceService evidence;
    private final MediaService media;
    private final WorkOrderAttachmentRepository attachments;
    private final EvidenceProperties properties;
    private final ObjectMapper json;
    private final Validator validator;

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    public WorkOrderResponse checkIn(UUID workOrderId, MultipartFile photo, String note, Long version, Boolean stopMachine) {
        String text = note == null || note.isBlank() ? null : note.strip();
        if (text != null && text.length() > NOTE_MAX) throw new BadRequestException("note is too long", Map.of("note", "at most " + NOTE_MAX + " characters"));
        if (photo == null || photo.isEmpty()) throw missing(CHECK_IN_PHOTO_REQUIRED, "photo");
        return workOrders.checkIn(workOrderId, text, version, stopMachine, attach(List.of(photo), AttachmentPhase.CHECK_IN));
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    public WorkOrderResponse checkOut(UUID workOrderId, List<MultipartFile> photos, String note, Long version, Boolean resolveLinkedAlerts, String lineVariances) {
        List<MultipartFile> given = photos == null ? List.of() : photos.stream().filter(p -> p != null && !p.isEmpty()).toList();
        if (given.isEmpty()) throw missing(CHECK_OUT_PHOTO_REQUIRED, "photos");
        if (given.size() > CHECK_OUT_PHOTOS_MAX)
            throw new BadRequestException("at most " + CHECK_OUT_PHOTOS_MAX + " check-out photos", Map.of("photos", "at most " + CHECK_OUT_PHOTOS_MAX));
        var request = new CheckOutRequest(note, variances(lineVariances), resolveLinkedAlerts, version);
        var violations = validator.validate(request);
        if (!violations.isEmpty())
            throw new BadRequestException("Invalid check-out", violations.stream().collect(Collectors.toMap(v -> field(v.getPropertyPath().toString()),
                    v -> v.getMessage(), (a, b) -> a)));
        return workOrders.checkOut(workOrderId, request, attach(given, AttachmentPhase.CHECK_OUT));
    }

    private List<LineVariance> variances(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return json.readValue(raw, VARIANCES);
        } catch (Exception ex) {
            throw new BadRequestException("lineVariances is not a JSON array of {lineId, reason}", Map.of("lineVariances", "JSON array of {lineId, reason}"));
        }
    }

    /** note, or lineVariances for anything inside it. */
    private static String field(String path) {
        return path.startsWith("lineVariances") ? "lineVariances" : path;
    }

    /** Validates the photos now; the returned step stores them for the locked work order (within its photo limit) and describes them for the history. */
    private Function<WorkOrder, ObjectNode> attach(List<MultipartFile> photos, AttachmentPhase phase) {
        List<ImageProcessor.ProcessedImage> images = new ArrayList<>();
        for (MultipartFile photo : photos) {
            evidence.limitUploads();
            images.add(media.prepare(photo, phase == AttachmentPhase.CHECK_IN ? "photo" : "photos"));
        }
        return order -> {
            if (phase == AttachmentPhase.CHECK_OUT && attachments.countActive(order.getId()) + images.size() > properties.maxAttachments())
                throw new ConflictException(EvidenceService.EVIDENCE_LIMIT_REACHED + ": a work order holds at most " + properties.maxAttachments()
                        + " photos; remove one first or send fewer");
            List<ObjectNode> stored = images.stream().map(image -> evidence.details(evidence.store(order, image, phase, null, null))).toList();
            if (stored.size() == 1) return stored.getFirst();
            ObjectNode details = stored.getFirst().deepCopy();
            details.set("attachments", JsonNodeFactory.instance.arrayNode().addAll(stored));
            return details;
        };
    }

    private static BadRequestException missing(String code, String part) {
        return new BadRequestException(code + ": send a photo taken at the machine (part " + part + ")", Map.of(part, code));
    }
}
