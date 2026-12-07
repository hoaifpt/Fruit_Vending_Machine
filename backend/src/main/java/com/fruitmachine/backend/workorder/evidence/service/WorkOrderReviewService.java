package com.fruitmachine.backend.workorder.evidence.service;

import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.workorder.dto.WorkOrderResponse;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.entity.WorkOrderEvent;
import com.fruitmachine.backend.workorder.enums.WorkOrderEventType;
import com.fruitmachine.backend.workorder.evidence.dto.WorkOrderAttachmentResponse;
import com.fruitmachine.backend.workorder.evidence.dto.WorkOrderReviewResponse;
import com.fruitmachine.backend.workorder.evidence.enums.AttachmentPhase;
import com.fruitmachine.backend.workorder.evidence.repository.MachineActivityQueries;
import com.fruitmachine.backend.workorder.evidence.repository.WorkOrderAttachmentRepository;
import com.fruitmachine.backend.workorder.repository.WorkOrderEventRepository;
import com.fruitmachine.backend.workorder.service.WorkOrderService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Issue #82 §6: the reviewer's view of a work order. Any status (a finished one shows what was approved); signed URLs are fresh on each call. */
@Service
@RequiredArgsConstructor
public class WorkOrderReviewService {
    private final WorkOrderService workOrders;
    private final WorkOrderEventRepository history;
    private final WorkOrderAttachmentRepository attachments;
    private final EvidenceService evidence;
    private final EvidenceRules rules;
    private final MachineActivityQueries activity;
    private final Clock clock;
    private final org.springframework.beans.factory.ObjectProvider<com.fruitmachine.backend.workorder.task.service.WorkOrderTaskService> tasks;

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_WORK_ORDER_REVIEW)
    public WorkOrderReviewResponse review(UUID id) {
        WorkOrder order = workOrders.findVisible(id);
        WorkOrderResponse view = workOrders.get(id);
        List<WorkOrderAttachmentResponse> photos = evidence.responses(attachments.findActive(id));
        List<WorkOrderReviewResponse.ReviewChecklistItem> checklist = view.checklist().stream()
                .map(item -> new WorkOrderReviewResponse.ReviewChecklistItem(item, photos.stream().filter(p -> item.id().equals(p.checklistItemId())).toList()))
                .toList();
        var groups = new WorkOrderReviewResponse.AttachmentGroups(phase(photos, AttachmentPhase.AT_MACHINE), phase(photos, AttachmentPhase.BEFORE),
                phase(photos, AttachmentPhase.AFTER), phase(photos, AttachmentPhase.CHECKLIST));
        List<WorkOrderEvent> events = history.findByWorkOrder(id);
        List<WorkOrderReviewResponse.Rejection> rejections = events.stream().filter(e -> e.getType() == WorkOrderEventType.REJECTED)
                .map(e -> new WorkOrderReviewResponse.Rejection(WorkOrderService.user(e.getActor()), e.getNote(), e.getCreatedAt())).toList();
        return new WorkOrderReviewResponse(view, checklist, groups, rules.missing(order), machineActivity(order, events), rejections,
                tasks.getObject().listFor(order));
    }

    /**
     * From the first start (all attempts) to the last submission (or the completion / cancellation), or open-ended while the work goes on.
     * The bounds are history rows' times, the same database clock as the machine's rows.
     */
    private WorkOrderReviewResponse.MachineActivity machineActivity(WorkOrder order, List<WorkOrderEvent> events) {
        Instant from = first(events, EnumSet.of(WorkOrderEventType.STARTED), false);
        if (from == null) return new WorkOrderReviewResponse.MachineActivity(null, null, List.of(), List.of());
        Instant to = switch (order.getStatus()) {
            case PENDING_REVIEW, DONE -> first(events, EnumSet.of(WorkOrderEventType.SUBMITTED, WorkOrderEventType.COMPLETED), true);
            case CANCELLED -> first(events, EnumSet.of(WorkOrderEventType.CANCELLED), true);
            default -> null;
        };
        Instant upper = to != null && !to.isBefore(from) ? to : clock.instant().plus(Duration.ofDays(1));
        return new WorkOrderReviewResponse.MachineActivity(from, to, activity.maintenanceCommands(order.getMachineId(), from, upper),
                activity.machineEvents(order.getMachineId(), from, upper));
    }

    private static Instant first(List<WorkOrderEvent> events, Set<WorkOrderEventType> types, boolean last) {
        Instant found = null;
        for (WorkOrderEvent event : events) {
            if (!types.contains(event.getType())) continue;
            if (!last) return event.getCreatedAt();
            found = event.getCreatedAt();
        }
        return found;
    }

    private static List<WorkOrderAttachmentResponse> phase(List<WorkOrderAttachmentResponse> photos, AttachmentPhase phase) {
        return photos.stream().filter(p -> p.phase() == phase).toList();
    }
}
