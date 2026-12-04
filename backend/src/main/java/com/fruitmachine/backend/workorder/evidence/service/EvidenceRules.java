package com.fruitmachine.backend.workorder.evidence.service;

import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.evidence.config.EvidenceProperties;
import com.fruitmachine.backend.workorder.evidence.entity.WorkOrderAttachment;
import com.fruitmachine.backend.workorder.evidence.entity.WorkOrderChecklistItem;
import com.fruitmachine.backend.workorder.evidence.enums.AttachmentPhase;
import com.fruitmachine.backend.workorder.evidence.repository.WorkOrderAttachmentRepository;
import com.fruitmachine.backend.workorder.evidence.repository.WorkOrderChecklistItemRepository;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Issue #82 §2: what a submission must carry. The backend can only enforce when and by whom the on-site photo was uploaded (AT_MACHINE
 * by the assignee after the start of the current attempt); the reviewer judges what it shows. Deleted attachments never count.
 */
@Component
@RequiredArgsConstructor
@EnableConfigurationProperties(EvidenceProperties.class)
public class EvidenceRules {
    public static final String EVIDENCE_INCOMPLETE = "EVIDENCE_INCOMPLETE";
    public static final String AT_MACHINE_PHOTO_REQUIRED = "AT_MACHINE_PHOTO_REQUIRED";
    public static final String BEFORE_PHOTO_REQUIRED = "BEFORE_PHOTO_REQUIRED";
    public static final String AFTER_PHOTO_REQUIRED = "AFTER_PHOTO_REQUIRED";
    public static final String CHECKLIST_INCOMPLETE = "CHECKLIST_INCOMPLETE";
    public static final String CHECKLIST_PHOTO_REQUIRED = "CHECKLIST_PHOTO_REQUIRED";

    private final EvidenceProperties properties;
    private final WorkOrderAttachmentRepository attachments;
    private final WorkOrderChecklistItemRepository checklistItems;

    /** 409 EVIDENCE_INCOMPLETE listing every missing item (also in fieldErrors, code -> what is missing). */
    public void check(WorkOrder order) {
        Map<String, String> missing = missing(order);
        if (missing.isEmpty()) return;
        throw new ConflictException(EVIDENCE_INCOMPLETE + ": " + String.join("; ", missing.values()), missing);
    }

    /** The rules not met now, in a stable order (code -> what is missing); empty when a submission would pass them. */
    public Map<String, String> missing(WorkOrder order) {
        List<WorkOrderAttachment> active = attachments.findActive(order.getId());
        Map<String, String> missing = new LinkedHashMap<>();
        UUID assigneeId = order.getAssignee() == null ? null : order.getAssignee().getId();
        long onSite = active.stream().filter(a -> a.getPhase() == AttachmentPhase.AT_MACHINE)
                .filter(a -> order.getStartedAt() != null && !a.getUploadedAt().isBefore(order.getStartedAt()))
                .filter(a -> a.getUploadedBy().getId().equals(assigneeId)).count();
        if (onSite < properties.atMachineMin())
            missing.put(AT_MACHINE_PHOTO_REQUIRED, "at least " + properties.atMachineMin() + " AT_MACHINE photo(s) of the machine taken by the assignee"
                    + " after the work order was (re)started; has " + onSite);
        long before = count(active, AttachmentPhase.BEFORE), after = count(active, AttachmentPhase.AFTER);
        if (before < properties.beforeMin(order.getType()))
            missing.put(BEFORE_PHOTO_REQUIRED, "at least " + properties.beforeMin(order.getType()) + " BEFORE photo(s) for " + order.getType() + "; has " + before);
        if (after < properties.afterMin(order.getType()))
            missing.put(AFTER_PHOTO_REQUIRED, "at least " + properties.afterMin(order.getType()) + " AFTER photo(s) for " + order.getType() + "; has " + after);
        List<WorkOrderChecklistItem> items = checklistItems.findByWorkOrderIds(List.of(order.getId()));
        String unchecked = items.stream().filter(i -> i.isRequired() && !i.isChecked()).map(WorkOrderChecklistItem::getLabel).collect(Collectors.joining(", "));
        if (!unchecked.isEmpty()) missing.put(CHECKLIST_INCOMPLETE, "required checklist items not checked: " + unchecked);
        Set<UUID> photographed = active.stream().map(WorkOrderAttachment::getChecklistItemId).filter(Objects::nonNull).collect(Collectors.toSet());
        String withoutPhoto = items.stream().filter(i -> i.isPhotoRequired() && !photographed.contains(i.getId())).map(WorkOrderChecklistItem::getLabel)
                .collect(Collectors.joining(", "));
        if (!withoutPhoto.isEmpty()) missing.put(CHECKLIST_PHOTO_REQUIRED, "checklist items without their CHECKLIST photo: " + withoutPhoto);
        return missing;
    }

    private static long count(List<WorkOrderAttachment> active, AttachmentPhase phase) {
        return active.stream().filter(a -> a.getPhase() == phase).count();
    }
}
