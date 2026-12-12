package com.fruitmachine.backend.workorder.service;

import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.common.time.BusinessCalendar;
import com.fruitmachine.backend.notification.enums.NotificationTargetType;
import com.fruitmachine.backend.notification.enums.NotificationType;
import com.fruitmachine.backend.notification.service.NotificationPublisher;
import com.fruitmachine.backend.notification.service.NotificationRequest;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.event.WorkOrderNotice;
import com.fruitmachine.backend.workorder.repository.WorkOrderRepository;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Portal notifications about work orders (issue #66), written after the work order committed in a transaction of their own: a
 * failure is logged and never undoes the work order. Texts are Vietnamese UI text; times are business-zone local times. Issue #106: each
 * kind has its notification type and targets the work order.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WorkOrderNotifier {
    private final WorkOrderRepository workOrders;
    private final NotificationPublisher publisher;
    private final BusinessCalendar calendar;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void on(WorkOrderNotice notice) {
        try {
            var order = workOrders.findDetailsById(notice.workOrderId()).orElse(null);
            if (order != null) publisher.write(request(notice, order).target(NotificationTargetType.WORK_ORDER, order.getId()).workOrder(order.getId())
                    .actor(notice.actorId()));
        } catch (RuntimeException ex) {
            log.error("Notification {} for work order {} could not be created", notice.kind(), notice.workOrderId(), ex);
        }
    }

    private NotificationRequest request(WorkOrderNotice notice, WorkOrder order) {
        String code = order.getCode();
        String machine = order.getMachine().getCode();
        String work = order.getType() + ", máy " + machine + ", hạn " + due(order) + ": " + order.getTitle();
        UUID assignee = order.getAssignee() == null ? null : order.getAssignee().getId();
        UUID creator = order.getCreatedBy() == null ? null : order.getCreatedBy().getId();
        AlertSeverity priority = order.getPriority().severity();
        AlertSeverity atLeastWarning = priority == AlertSeverity.INFO ? AlertSeverity.WARNING : priority;
        return switch (notice.kind()) {
            case ASSIGNED -> NotificationRequest.of(NotificationType.WORK_ORDER_ASSIGNED, "Bạn được giao " + code, work).to(assignee).severity(priority);
            case UNASSIGNED -> NotificationRequest.of(NotificationType.WORK_ORDER_UNASSIGNED, code + " không còn giao cho bạn",
                    "Máy " + machine + ": " + order.getTitle() + ". Bạn không cần làm tiếp.").to(notice.previousAssigneeId());
            case UPDATED -> NotificationRequest.of(NotificationType.WORK_ORDER_UPDATED, code + " đã thay đổi", work).to(assignee).severity(priority);
            case DUE_SOON -> NotificationRequest.of(NotificationType.WORK_ORDER_DUE_SOON, code + " sắp đến hạn", work).to(assignee).severity(atLeastWarning)
                    // A new due time announces again.
                    .dedupe("WORK_ORDER_DUE_SOON:" + order.getId() + ":" + order.getDueAt());
            case SYSTEM_CREATED -> {
                String message = order.getType() + " (" + order.getSource() + "), máy " + machine + ": " + order.getTitle();
                // Issue #101: a scheduled work order is unassigned only when the plan's default assignee is missing or no longer valid.
                if (order.getSource() == com.fruitmachine.backend.workorder.enums.WorkOrderSource.SCHEDULE)
                    message += ". Lịch bảo trì chưa có người làm mặc định hoặc người làm mặc định không còn hợp lệ: hãy phân công.";
                yield NotificationRequest.of(NotificationType.WORK_ORDER_SYSTEM_CREATED, "Công việc mới " + code + " chưa được giao", message)
                        .toHoldersOf(Permissions.WORK_ORDER_MANAGE).severity(priority);
            }
            case COMPLETED -> NotificationRequest.of(NotificationType.WORK_ORDER_COMPLETED, code + " đã hoàn thành",
                    "Máy " + machine + ": " + order.getResultNote()).to(creator).to(assignee);
            case CANCELLED -> NotificationRequest.of(NotificationType.WORK_ORDER_CANCELLED, code + " đã bị hủy",
                    "Máy " + machine + ": " + order.getCancelReason()).to(creator).to(assignee);
            // Issue #106: the managers too, also when someone is assigned.
            case OVERDUE -> NotificationRequest.of(NotificationType.WORK_ORDER_OVERDUE, code + " đã quá hạn", work
                            + (order.getAssignee() == null ? " (chưa giao)" : " (người làm: " + order.getAssignee().getFullName() + ")"))
                    .to(assignee).toHoldersOf(Permissions.WORK_ORDER_MANAGE).severity(atLeastWarning);
            case SUBMITTED -> NotificationRequest.of(NotificationType.WORK_ORDER_SUBMITTED, code + " chờ duyệt",
                    order.getType() + ", máy " + machine + ": " + order.getResultNote()).toHoldersOf(Permissions.WORK_ORDER_REVIEW);
            case APPROVED -> NotificationRequest.of(NotificationType.WORK_ORDER_APPROVED, code + " đã được duyệt",
                    "Máy " + machine + ": " + order.getResultNote()).to(creator).to(assignee);
            case REJECTED -> NotificationRequest.of(NotificationType.WORK_ORDER_REJECTED, code + " bị trả lại, cần làm lại",
                    "Máy " + machine + ": " + order.getReviewNote()).to(assignee).severity(atLeastWarning);
            case REVIEW_REMINDER -> NotificationRequest.of(NotificationType.WORK_ORDER_REVIEW_REMINDER, code + " chờ duyệt đã lâu",
                            order.getType() + ", máy " + machine + ", gửi duyệt lúc " + time(order.getSubmittedAt()) + ": " + order.getResultNote())
                    .toHoldersOf(Permissions.WORK_ORDER_REVIEW).severity(atLeastWarning);
            case TASK_ADDED -> NotificationRequest.of(NotificationType.WORK_ORDER_TASK_ADDED, code + " có công việc mới",
                    "Máy " + machine + ": đã thêm việc cần làm ở cột, xem danh sách việc của phiếu.").to(assignee).severity(priority);
        };
    }

    private String time(java.time.Instant instant) {
        return instant == null ? "không rõ" : DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy").withZone(calendar.zone()).format(instant);
    }

    private String due(WorkOrder order) {
        return order.getDueAt() == null ? "không có" : DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy").withZone(calendar.zone()).format(order.getDueAt());
    }
}
