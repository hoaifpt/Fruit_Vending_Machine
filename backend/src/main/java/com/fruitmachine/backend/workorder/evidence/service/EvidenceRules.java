package com.fruitmachine.backend.workorder.evidence.service;

import com.fruitmachine.backend.workorder.enums.WorkOrderSource;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.evidence.config.EvidenceProperties;
import com.fruitmachine.backend.workorder.evidence.entity.WorkOrderAttachment;
import com.fruitmachine.backend.workorder.evidence.entity.WorkOrderChecklistItem;
import com.fruitmachine.backend.workorder.evidence.repository.WorkOrderAttachmentRepository;
import com.fruitmachine.backend.workorder.evidence.repository.WorkOrderChecklistItemRepository;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Issue #109: what a check-out needs besides its photo: required checklist items ticked, items that ask for a photo photographed. Issue #170: for
 * every work order that has checklist items (any source, any type). Removed photos never count.
 */
@Component
@RequiredArgsConstructor
@EnableConfigurationProperties(EvidenceProperties.class)
public class EvidenceRules {
    public static final String EVIDENCE_INCOMPLETE = "EVIDENCE_INCOMPLETE";
    public static final String CHECKLIST_INCOMPLETE = "CHECKLIST_INCOMPLETE";
    public static final String CHECKLIST_PHOTO_REQUIRED = "CHECKLIST_PHOTO_REQUIRED";

    private final WorkOrderAttachmentRepository attachments;
    private final WorkOrderChecklistItemRepository checklistItems;

    /**
     * 409 EVIDENCE_INCOMPLETE; issue #170: one field error "checklist" per kind (CHECKLIST_INCOMPLETE, CHECKLIST_PHOTO_REQUIRED) with params.items = the
     * labels. params keep the texts by code (as before).
     */
    public void check(WorkOrder order) {
        List<WorkOrderChecklistItem> items = checklistItems.findByWorkOrderIds(List.of(order.getId()));
        if (items.isEmpty()) return;
        List<String> unchecked = items.stream().filter(i -> i.isRequired() && !i.isChecked()).map(WorkOrderChecklistItem::getLabel).toList();
        Set<UUID> photographed = attachments.findActive(order.getId()).stream().map(WorkOrderAttachment::getChecklistItemId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        List<String> withoutPhoto = items.stream().filter(i -> i.isPhotoRequired() && !photographed.contains(i.getId())).map(WorkOrderChecklistItem::getLabel).toList();
        Map<String, String> texts = new LinkedHashMap<>();
        List<com.fruitmachine.backend.common.error.FieldErrorItem> fields = new java.util.ArrayList<>();
        if (!unchecked.isEmpty()) {
            String text = "required checklist items not checked: " + String.join(", ", unchecked);
            texts.put(CHECKLIST_INCOMPLETE, text);
            fields.add(com.fruitmachine.backend.common.error.FieldErrorItem.of("checklist", com.fruitmachine.backend.common.error.ErrorCode.CHECKLIST_INCOMPLETE,
                    Map.of("items", unchecked), text));
        }
        if (!withoutPhoto.isEmpty()) {
            String text = "checklist items without their CHECKLIST photo: " + String.join(", ", withoutPhoto);
            texts.put(CHECKLIST_PHOTO_REQUIRED, text);
            fields.add(com.fruitmachine.backend.common.error.FieldErrorItem.of("checklist", com.fruitmachine.backend.common.error.ErrorCode.CHECKLIST_PHOTO_REQUIRED,
                    Map.of("items", withoutPhoto), text));
        }
        if (fields.isEmpty()) return;
        throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.EVIDENCE_INCOMPLETE, texts,
                EVIDENCE_INCOMPLETE + ": " + String.join("; ", texts.values()), fields);
    }
}
