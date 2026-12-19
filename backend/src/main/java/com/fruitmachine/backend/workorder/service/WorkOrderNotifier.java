package com.fruitmachine.backend.workorder.service;

import com.fruitmachine.backend.notification.text.NotificationTexts;
import com.fruitmachine.backend.user.repository.UserRepository;
import com.fruitmachine.backend.user.entity.User;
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
    private final UserRepository users;
    private final BusinessCalendar calendar;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void on(WorkOrderNotice notice) {
        try {
            var order = workOrders.findDetailsById(notice.workOrderId()).orElse(null);
            if (order == null) return;
            var request = request(notice, order).target(NotificationTargetType.WORK_ORDER, order.getId()).workOrder(order.getId()).actor(notice.actorId());
            if (notice.kind() == WorkOrderNotice.Kind.DONE || notice.kind() == WorkOrderNotice.Kind.CANCELLED) request = withPendingReports(request, notice, order);
            publisher.write(request);
        } catch (RuntimeException ex) {
            log.error("Notification {} for work order {} could not be created", notice.kind(), notice.workOrderId(), ex);
        }
    }

    /**
     * Issue #162: Vietnamese, the type and the job named, never an enum: title "{what happened} phiếu {type} {WO}", message "Máy {machine}, hạn
     * {due}: {title}" (+ the reason of a decline or cancel).
     */
    private NotificationRequest request(WorkOrderNotice notice, WorkOrder order) {
        String code = order.getCode();
        String machine = order.getMachine().getCode();
        String kind = NotificationTexts.workOrder(order.getType());
        String work = "Máy " + machine + ", hạn " + due(order) + ": " + order.getTitle();
        UUID assignee = order.getAssignee() == null ? null : order.getAssignee().getId();
        UUID creator = order.getCreatedBy() == null ? null : order.getCreatedBy().getId();
        AlertSeverity priority = order.getPriority().severity();
        AlertSeverity atLeastWarning = priority == AlertSeverity.INFO ? AlertSeverity.WARNING : priority;
        return switch (notice.kind()) {
            case ASSIGNED -> NotificationRequest.of(NotificationType.WORK_ORDER_ASSIGNED, "Bạn được giao " + kind + " " + code, work).to(assignee).severity(priority);
            case UNASSIGNED -> NotificationRequest.of(NotificationType.WORK_ORDER_UNASSIGNED, "Bạn không còn được giao " + kind + " " + code,
                    "Máy " + machine + ": " + order.getTitle() + ". Bạn không cần làm tiếp.").to(notice.previousAssigneeId());
            case UPDATED -> NotificationRequest.of(NotificationType.WORK_ORDER_UPDATED, "Đã sửa " + kind + " " + code, work).to(assignee).severity(priority);
            case DUE_SOON -> NotificationRequest.of(NotificationType.WORK_ORDER_DUE_SOON, "Sắp đến hạn " + kind + " " + code, work).to(assignee).severity(atLeastWarning)
                    // A new due time announces again.
                    .dedupe("WORK_ORDER_DUE_SOON:" + order.getId() + ":" + order.getDueAt());
            case SYSTEM_CREATED -> {
                String message = work;
                // Issue #101: a scheduled work order is unassigned only when the plan's default assignee is missing or no longer valid.
                if (order.getSource() == com.fruitmachine.backend.workorder.enums.WorkOrderSource.SCHEDULE)
                    message += ". Lịch bảo trì chưa có người làm mặc định hoặc người làm mặc định không còn hợp lệ: hãy phân công.";
                yield NotificationRequest.of(NotificationType.WORK_ORDER_SYSTEM_CREATED, "Có " + kind + " mới " + code + " chưa giao", message)
                        .toHoldersOf(Permissions.WORK_ORDER_MANAGE).severity(priority);
            }
            case ACCEPTED -> NotificationRequest.of(NotificationType.WORK_ORDER_ACCEPTED, name(order.getAssignee()) + " đã nhận " + kind + " " + code, work).to(creator);
            // Issue #109: nobody has it any more; the managers assign it again.
            case DECLINED -> NotificationRequest.of(NotificationType.WORK_ORDER_DECLINED,
                            name(users.findById(notice.previousAssigneeId()).orElse(null)) + " từ chối " + kind + " " + code,
                            "Máy " + machine + ": " + order.getTitle() + ". Lý do: " + notice.reason())
                    .toHoldersOf(Permissions.WORK_ORDER_MANAGE).severity(atLeastWarning);
            case DONE -> NotificationRequest.of(NotificationType.WORK_ORDER_DONE, NotificationTexts.workOrderType(order.getType()) + " hoàn tất: " + order.getTitle(),
                    code + " · máy " + machine + " · " + name(order.getCompletedBy()) + (order.getResultNote() == null ? "" : ". Ghi chú: " + order.getResultNote()))
                    .to(creator).toHoldersOf(Permissions.WORK_ORDER_MANAGE);
            case CANCELLED -> NotificationRequest.of(NotificationType.WORK_ORDER_CANCELLED, "Đã hủy " + kind + " " + code,
                    "Máy " + machine + ": " + order.getTitle() + ". Lý do: " + order.getCancelReason()).to(creator).to(assignee);
            // Issue #106: the managers too, also when someone is assigned.
            case OVERDUE -> NotificationRequest.of(NotificationType.WORK_ORDER_OVERDUE, "Quá hạn " + kind + " " + code, work
                            + (order.getAssignee() == null ? " (chưa giao)" : " (người làm: " + order.getAssignee().getFullName() + ")"))
                    .to(assignee).toHoldersOf(Permissions.WORK_ORDER_MANAGE).severity(atLeastWarning);
            case TASK_ADDED -> NotificationRequest.of(NotificationType.WORK_ORDER_TASK_ADDED, "Thêm việc vào " + kind + " " + code,
                    "Máy " + machine + ": đã thêm việc cần làm ở ngăn, xem danh sách việc của phiếu.").to(assignee).severity(priority);
        };
    }

    /**
     * Issue #164 (RUN-4): a finished or cancelled work order whose customer reports still wait for a decision says so in its own notification
     * (one event, one notification), also to the CUSTOMER_REPORT_MANAGE holders; it opens the report when there is exactly one.
     */
    private NotificationRequest withPendingReports(NotificationRequest request, WorkOrderNotice notice, WorkOrder order) {
        var pending = jdbc.query("SELECT id, code FROM customer_reports WHERE work_order_id = ? AND status IN ('NEW', 'IN_REVIEW') ORDER BY created_at, id",
                (rs, row) -> java.util.Map.entry(rs.getObject(1, UUID.class), rs.getString(2)), order.getId());
        if (pending.isEmpty()) return request;
        String codes = String.join(", ", pending.stream().map(java.util.Map.Entry::getValue).toList());
        request = request.appendMessage(notice.kind() == WorkOrderNotice.Kind.DONE ? " Phản ánh " + codes + " chờ giải quyết." : " Phản ánh " + codes + " chưa được xử lý.")
                .toHoldersOf(Permissions.CUSTOMER_REPORT_MANAGE);
        if (pending.size() == 1) request = request.target(NotificationTargetType.CUSTOMER_REPORT, pending.getFirst().getKey());
        return request;
    }

    private static String name(User user) {
        return user == null ? "Người làm" : user.getFullName();
    }

    private String due(WorkOrder order) {
        return NotificationTexts.time(order.getDueAt(), calendar.zone());
    }
}
