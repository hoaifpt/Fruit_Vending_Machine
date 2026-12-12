package com.fruitmachine.backend.workorder.evidence.service;

import com.fruitmachine.backend.media.service.ImageProcessor;
import org.springframework.data.domain.Sort;
import com.fruitmachine.backend.workorder.evidence.dto.WorkOrderAttachmentPageResponse;
import com.fruitmachine.backend.common.request.PageQuery;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.customerreport.ratelimit.TooManyRequestsException;
import com.fruitmachine.backend.media.entity.MediaFile;
import com.fruitmachine.backend.media.enums.MediaKind;
import com.fruitmachine.backend.media.service.MediaAudit;
import com.fruitmachine.backend.media.service.MediaService;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.user.repository.UserRepository;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.enums.WorkOrderEventType;
import com.fruitmachine.backend.workorder.evidence.config.EvidenceProperties;
import com.fruitmachine.backend.workorder.evidence.dto.WorkOrderAttachmentResponse;
import com.fruitmachine.backend.workorder.evidence.entity.WorkOrderAttachment;
import com.fruitmachine.backend.workorder.evidence.enums.AttachmentPhase;
import com.fruitmachine.backend.workorder.evidence.enums.EvidenceFlag;
import com.fruitmachine.backend.workorder.evidence.repository.WorkOrderAttachmentRepository;
import com.fruitmachine.backend.workorder.evidence.repository.WorkOrderChecklistItemRepository;
import com.fruitmachine.backend.workorder.service.WorkOrderService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Limit;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Issue #82 §3: photo evidence of a work order, stored through the media pipeline in the private container (work-orders/{workOrderId}/...).
 * Uploads by the executor while IN_PROGRESS; removal (soft delete) by the uploader while IN_PROGRESS. Issue #109: the check-in and check-out
 * photos come through CheckInOutService and stay. Signed URLs are never logged.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvidenceService {
    public static final String EVIDENCE_LIMIT_REACHED = "EVIDENCE_LIMIT_REACHED";
    public static final String CHECK_PHOTO_KEPT = "CHECK_PHOTO_KEPT";
    private static final Duration RATE_WINDOW = Duration.ofMinutes(1);

    private final WorkOrderService workOrders;
    private final WorkOrderAttachmentRepository attachments;
    private final WorkOrderChecklistItemRepository checklistItems;
    private final MediaService media;
    private final UserRepository users;
    private final SlidingWindowRateLimiter limiter;
    private final EvidenceProperties properties;
    private final Clock clock;
    private final jakarta.persistence.EntityManager entityManager;

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    public WorkOrderAttachmentResponse upload(UUID workOrderId, MultipartFile file, AttachmentPhase phase, UUID checklistItemId, String caption) {
        limitUploads();
        if (phase == AttachmentPhase.CHECK_IN || phase == AttachmentPhase.CHECK_OUT)
            throw new BadRequestException("phase " + phase + " comes with the check-in / check-out", Map.of("phase", "AT_MACHINE, BEFORE, AFTER or CHECKLIST"));
        if (phase == null) throw new BadRequestException("phase is required", Map.of("phase", "AT_MACHINE, BEFORE, AFTER or CHECKLIST"));
        if ((phase == AttachmentPhase.CHECKLIST) != (checklistItemId != null))
            throw new BadRequestException("checklistItemId is required for phase CHECKLIST and only there",
                    Map.of("checklistItemId", "required for phase CHECKLIST, not allowed for other phases"));
        String text = caption == null || caption.isBlank() ? null : caption.strip();
        if (text != null && text.length() > 300) throw new BadRequestException("caption is too long", Map.of("caption", "at most 300 characters"));
        // Decode and re-encode before any lock: the slow part of the request.
        var image = media.prepare(file, "file");
        WorkOrder order = workOrders.lockInProgress(workOrderId);
        if (checklistItemId != null && !checklistItems.existsByIdAndWorkOrderId(checklistItemId, order.getId()))
            throw new ResourceNotFoundException("Checklist item not found on this work order");
        if (attachments.countActive(order.getId()) >= properties.maxAttachments())
            throw new ConflictException(EVIDENCE_LIMIT_REACHED + ": a work order holds at most " + properties.maxAttachments() + " photos; remove one first");
        WorkOrderAttachment attachment = store(order, image, phase, checklistItemId, text);
        workOrders.recordEvent(order, WorkOrderEventType.ATTACHMENT_ADDED, text, details(attachment));
        log.info("Work order {} attachment {} ({}) stored as {}", order.getCode(), attachment.getId(), phase, attachment.getMedia().getBlobName());
        return responses(List.of(attachment)).getFirst();
    }

    /** 429 beyond the uploads per user and minute; checked before the photo is decoded. */
    void limitUploads() {
        limiter.tryAcquire("work-order-evidence:" + MediaAudit.actorId(), properties.uploadsPerMinute(), RATE_WINDOW).ifPresent(wait -> {
            throw new TooManyRequestsException(wait);
        });
    }

    /** Stores the photo and its row for a locked work order, in the caller's transaction. */
    WorkOrderAttachment store(WorkOrder order, ImageProcessor.ProcessedImage image, AttachmentPhase phase, UUID checklistItemId, String caption) {
        UUID actorId = MediaAudit.actorId();
        MediaFile stored = media.store(MediaKind.WORK_ORDER_EVIDENCE, image, order.getId(), actorId);
        var attachment = new WorkOrderAttachment();
        attachment.setWorkOrderId(order.getId());
        attachment.setMediaId(stored.getId());
        attachment.setPhase(phase);
        attachment.setChecklistItemId(checklistItemId);
        attachment.setCaption(caption);
        attachment.setUploadedBy(users.getReferenceById(actorId));
        attachment.setUploadedAt(now());
        attachment.setDuplicateOfAttachmentId(attachments.findDuplicates(stored.getSha256(), order.getId(), Limit.of(1)).stream().findFirst().orElse(null));
        attachments.saveAndFlush(attachment);
        // Loads the read-only media / uploader associations of the new row.
        entityManager.refresh(attachment);
        return attachment;
    }

    /** What the history keeps about a photo. */
    ObjectNode details(WorkOrderAttachment attachment) {
        MediaFile stored = attachment.getMedia();
        ObjectNode details = JsonNodeFactory.instance.objectNode().put("attachmentId", attachment.getId().toString()).put("phase", attachment.getPhase().name())
                .put("mediaId", stored.getId().toString()).put("blobName", stored.getBlobName());
        if (attachment.getChecklistItemId() != null) details.put("checklistItemId", attachment.getChecklistItemId().toString());
        details.set("flags", JsonNodeFactory.instance.arrayNode().addAll(flags(attachment, stored).stream().map(f -> JsonNodeFactory.instance.textNode(f.name())).toList()));
        return details;
    }

    /** Soft delete by the uploader while IN_PROGRESS; the row and the media stay. Removing an already removed attachment changes nothing. */
    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    public void delete(UUID workOrderId, UUID attachmentId) {
        WorkOrder order = workOrders.lockInProgress(workOrderId);
        WorkOrderAttachment attachment = attachments.findByIdAndWorkOrderId(attachmentId, order.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Attachment not found"));
        UUID actorId = MediaAudit.actorId();
        if (!attachment.getUploadedBy().getId().equals(actorId)) throw new AccessDeniedException("Only the uploader can remove an attachment");
        if (attachment.isDeleted()) return;
        if (attachment.getPhase() == AttachmentPhase.CHECK_IN || attachment.getPhase() == AttachmentPhase.CHECK_OUT)
            throw new ConflictException(CHECK_PHOTO_KEPT + ": the check-in and check-out photos stay with the work order");
        attachment.setDeletedAt(now());
        attachment.setDeletedBy(users.getReferenceById(actorId));
        attachments.flush();
        workOrders.recordEvent(order, WorkOrderEventType.ATTACHMENT_REMOVED, null, JsonNodeFactory.instance.objectNode()
                .put("attachmentId", attachment.getId().toString()).put("phase", attachment.getPhase().name()));
    }

    /** Attachments not removed, one page, with fresh signed URLs. */
    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_WORK_ORDER_READ_ASSIGNED)
    public WorkOrderAttachmentPageResponse list(UUID workOrderId, int page, int size, String sort) {
        var pageable = PageQuery.of(page, size, sort, "uploadedAt,asc", Set.of("uploadedAt", "phase"), Sort.by("id"));
        WorkOrder order = workOrders.findVisible(workOrderId);
        var result = attachments.findActivePage(order.getId(), pageable);
        return new WorkOrderAttachmentPageResponse(responses(result.getContent()), page, size, result.getTotalElements(), result.getTotalPages());
    }

    /** For readers that already checked access (the work log). */
    @Transactional(readOnly = true)
    public List<WorkOrderAttachmentResponse> responses(List<WorkOrderAttachment> page) {
        if (page.isEmpty()) return List.of();
        Map<UUID, WorkOrderAttachmentRepository.AttachmentOwner> owners = attachments.findOwners(page.stream()
                        .map(WorkOrderAttachment::getDuplicateOfAttachmentId).filter(Objects::nonNull).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(WorkOrderAttachmentRepository.AttachmentOwner::getAttachmentId, Function.identity()));
        return page.stream().map(a -> {
            MediaFile file = a.getMedia();
            var owner = a.getDuplicateOfAttachmentId() == null ? null : owners.get(a.getDuplicateOfAttachmentId());
            return new WorkOrderAttachmentResponse(a.getId(), a.getWorkOrderId(), a.getPhase(), a.getChecklistItemId(), a.getCaption(),
                    WorkOrderService.user(a.getUploadedBy()), a.getUploadedAt(), file.getCapturedAt(), file.getContentType(), file.getWidth(), file.getHeight(),
                    flags(a, file),
                    owner == null ? null : new WorkOrderAttachmentResponse.DuplicateOf(owner.getAttachmentId(), owner.getWorkOrderId(), owner.getWorkOrderCode()),
                    media.signedUrl(file), media.signedThumbnailUrl(file));
        }).toList();
    }

    private List<EvidenceFlag> flags(WorkOrderAttachment attachment, MediaFile file) {
        List<EvidenceFlag> flags = new ArrayList<>();
        if (file.getCapturedAt() == null) flags.add(EvidenceFlag.CAPTURE_TIME_MISSING);
        else if (Duration.between(file.getCapturedAt(), attachment.getUploadedAt()).abs().compareTo(properties.captureTimeTolerance()) > 0)
            flags.add(EvidenceFlag.CAPTURE_TIME_MISMATCH);
        if (attachment.getDuplicateOfAttachmentId() != null) flags.add(EvidenceFlag.DUPLICATE_PHOTO);
        return flags;
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
