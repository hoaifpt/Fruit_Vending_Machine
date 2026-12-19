package com.fruitmachine.backend.workorder.evidence.service;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.maintenanceplan.entity.MaintenancePlanChecklistItem;
import com.fruitmachine.backend.maintenanceplan.repository.MaintenancePlanChecklistItemRepository;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.user.repository.UserRepository;
import com.fruitmachine.backend.media.service.MediaAudit;
import com.fruitmachine.backend.workorder.dto.WorkOrderResponse;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.enums.WorkOrderEventType;
import com.fruitmachine.backend.workorder.evidence.dto.CheckChecklistItemRequest;
import com.fruitmachine.backend.workorder.evidence.dto.ChecklistItemInput;
import com.fruitmachine.backend.workorder.evidence.dto.ReplaceChecklistRequest;
import com.fruitmachine.backend.workorder.evidence.entity.WorkOrderChecklistItem;
import com.fruitmachine.backend.workorder.evidence.repository.WorkOrderChecklistItemRepository;
import com.fruitmachine.backend.workorder.service.WorkOrderService;
import jakarta.validation.Valid;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/**
 * Issue #82 §4: checklists. An Admin sets a work order's checklist before the work starts; maintenance plans carry a template copied
 * into each generated work order; the executor ticks items while IN_PROGRESS (unticking allowed until the check-out).
 */
@Service
@Validated
@RequiredArgsConstructor
public class ChecklistService {
    private final WorkOrderService workOrders;
    private final WorkOrderChecklistItemRepository items;
    private final MaintenancePlanChecklistItemRepository templates;
    private final UserRepository users;
    private final Clock clock;

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    public WorkOrderResponse replace(UUID workOrderId, @Valid ReplaceChecklistRequest request) {
        WorkOrder order = workOrders.lockForChecklist(workOrderId, request.version());
        items.deleteByWorkOrder(order.getId());
        int position = 1;
        for (ChecklistItemInput input : request.items()) items.save(item(order.getId(), position++, input.label(), input.isRequired(), input.isPhotoRequired()));
        items.flush();
        workOrders.recordEvent(order, WorkOrderEventType.UPDATED, null, JsonNodeFactory.instance.objectNode().put("checklistItems", request.items().size()));
        return workOrders.get(order.getId());
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    public WorkOrderResponse check(UUID workOrderId, UUID itemId, @Valid CheckChecklistItemRequest request) {
        WorkOrder order = workOrders.lockInProgress(workOrderId);
        WorkOrderChecklistItem item = items.findForUpdate(itemId, order.getId()).orElseThrow(() -> new ResourceNotFoundException("Checklist item not found"));
        boolean checked = request.checked();
        if (item.isChecked() == checked && Objects.equals(item.getNote(), request.note())) return workOrders.get(order.getId());
        if (checked) {
            item.setCheckedAt(clock.instant().truncatedTo(ChronoUnit.MICROS));
            item.setCheckedBy(users.getReferenceById(MediaAudit.actorId()));
        } else {
            item.setCheckedAt(null);
            item.setCheckedBy(null);
        }
        item.setNote(request.note());
        items.flush();
        workOrders.recordEvent(order, checked ? WorkOrderEventType.CHECKLIST_CHECKED : WorkOrderEventType.CHECKLIST_UNCHECKED, request.note(),
                JsonNodeFactory.instance.objectNode().put("checklistItemId", item.getId().toString()).put("label", item.getLabel()));
        return workOrders.get(order.getId());
    }

    /** Issue #164: whether the work order has a checklist item. */
    @Transactional(readOnly = true)
    public boolean hasItems(UUID workOrderId) {
        return items.existsByWorkOrderId(workOrderId);
    }

    /** Plan generation (issue #70): the plan's template becomes the new work order's checklist, in the caller's transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public int copyFromPlan(UUID planId, UUID workOrderId) {
        List<MaintenancePlanChecklistItem> template = templates.findByPlanIdOrderByPosition(planId);
        for (MaintenancePlanChecklistItem t : template) items.save(item(workOrderId, t.getPosition(), t.getLabel(), t.isRequired(), t.isPhotoRequired()));
        items.flush();
        return template.size();
    }

    private static WorkOrderChecklistItem item(UUID workOrderId, int position, String label, boolean required, boolean photoRequired) {
        var item = new WorkOrderChecklistItem();
        item.setWorkOrderId(workOrderId);
        item.setPosition(position);
        item.setLabel(label);
        item.setRequired(required);
        item.setPhotoRequired(photoRequired);
        return item;
    }
}
