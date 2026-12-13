package com.fruitmachine.backend.workorder.evidence.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.entity.WorkOrderEvent;
import com.fruitmachine.backend.workorder.enums.WorkOrderEventType;
import com.fruitmachine.backend.workorder.enums.WorkOrderStatus;
import com.fruitmachine.backend.workorder.evidence.dto.WorkLogResponse;
import com.fruitmachine.backend.workorder.evidence.dto.WorkLogResponse.WorkLogAlert;
import com.fruitmachine.backend.workorder.evidence.dto.WorkLogResponse.WorkLogNote;
import com.fruitmachine.backend.workorder.evidence.dto.WorkLogResponse.WorkLogWorkOrder;
import com.fruitmachine.backend.workorder.evidence.dto.WorkOrderAttachmentResponse;
import com.fruitmachine.backend.workorder.evidence.enums.AttachmentPhase;
import com.fruitmachine.backend.workorder.evidence.repository.WorkLogQueries;
import com.fruitmachine.backend.workorder.evidence.repository.WorkOrderAttachmentRepository;
import com.fruitmachine.backend.workorder.repository.WorkOrderAlertRepository;
import com.fruitmachine.backend.workorder.repository.WorkOrderEventRepository;
import com.fruitmachine.backend.workorder.service.WorkOrderService;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issue #109: the work log of a DONE or CANCELLED work order, put together from its history, photos, commands and stock movements.
 * Work orders finished before check-in / check-out existed show their start and submission instead.
 */
@Service
@RequiredArgsConstructor
public class WorkLogService {
    public static final String WORK_ORDER_NOT_FINISHED = "WORK_ORDER_NOT_FINISHED";
    private static final Set<WorkOrderEventType> NOTES = EnumSet.of(WorkOrderEventType.NOTE, WorkOrderEventType.CHECKED_IN, WorkOrderEventType.CHECKED_OUT,
            WorkOrderEventType.SUBMITTED, WorkOrderEventType.REJECTED, WorkOrderEventType.APPROVED, WorkOrderEventType.AUTO_APPROVED,
            WorkOrderEventType.COMPLETED, WorkOrderEventType.CANCELLED);

    private final WorkOrderService workOrders;
    private final WorkOrderEventRepository history;
    private final WorkOrderAlertRepository links;
    private final WorkOrderAttachmentRepository attachments;
    private final EvidenceService evidence;
    private final WorkLogQueries queries;

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_WORK_ORDER_READ_ASSIGNED)
    public WorkLogResponse get(UUID id) {
        WorkOrder order = workOrders.findVisible(id);
        if (!order.getStatus().finished())
            throw new ConflictException(WORK_ORDER_NOT_FINISHED + ": the work log is available once the work order is DONE or CANCELLED (status " + order.getStatus() + ")");
        List<WorkOrderEvent> events = history.findByWorkOrder(id);
        List<WorkOrderAttachmentResponse> photos = evidence.responses(attachments.findActive(id));
        var checkInPhoto = photo(photos, AttachmentPhase.CHECK_IN);
        var checkOutPhotos = photos.stream().filter(p -> p.phase() == AttachmentPhase.CHECK_OUT).toList();
        Instant in = firstOf(order.getCheckedInAt(), order.getStartedAt());
        Instant out = firstOf(order.getCheckedOutAt(), order.getSubmittedAt(), order.getCompletedAt());
        return new WorkLogResponse(
                new WorkLogWorkOrder(order.getId(), order.getCode(), order.getType(), order.getStatus(), order.getMachine().getCode()),
                WorkOrderService.user(order.getAssignee()), assignedAt(events), order.getAcceptedAt(), in, out,
                in == null || out == null ? null : Duration.between(in, out).toMinutes(), checkInPhoto, checkOutPhotos,
                photos.stream().filter(p -> p != checkInPhoto && !checkOutPhotos.contains(p)).toList(), queries.commands(id), queries.stock(id),
                events.stream().filter(e -> NOTES.contains(e.getType()) && e.getNote() != null)
                        .map(e -> new WorkLogNote(e.getCreatedAt(), WorkOrderService.user(e.getActor()), e.getNote())).toList(),
                resolvedAlerts(id, events));
    }

    /** The last time it was given to someone: an assignment, or the creation with an assignee. */
    private static Instant assignedAt(List<WorkOrderEvent> events) {
        Instant at = null;
        for (WorkOrderEvent event : events)
            if (event.getType() == WorkOrderEventType.ASSIGNED || (event.getType() == WorkOrderEventType.CREATED && event.getStatusAfter() == WorkOrderStatus.ASSIGNED))
                at = event.getCreatedAt();
        return at;
    }

    private List<WorkLogAlert> resolvedAlerts(UUID id, List<WorkOrderEvent> events) {
        Set<String> resolved = new HashSet<>();
        for (WorkOrderEvent event : events) {
            JsonNode ids = event.getDetails() == null ? null : event.getDetails().get("resolvedAlertIds");
            if (ids != null) ids.forEach(alert -> resolved.add(alert.asText()));
        }
        return links.findLinkedAlerts(List.of(id)).stream().filter(a -> resolved.contains(a.getAlertId().toString()))
                .map(a -> new WorkLogAlert(a.getAlertId(), a.getType())).toList();
    }

    private static WorkOrderAttachmentResponse photo(List<WorkOrderAttachmentResponse> photos, AttachmentPhase phase) {
        return photos.stream().filter(p -> p.phase() == phase).findFirst().orElse(null);
    }

    private static Instant firstOf(Instant... candidates) {
        return Stream.of(candidates).filter(Objects::nonNull).findFirst().orElse(null);
    }
}
