package com.fruitmachine.backend.maintenanceplan.service;

import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.maintenanceplan.event.MaintenancePlanSkippedEvent;
import com.fruitmachine.backend.maintenanceplan.repository.MaintenancePlanRepository;
import com.fruitmachine.backend.notification.entity.Notification;
import com.fruitmachine.backend.notification.repository.NotificationRepository;
import com.fruitmachine.backend.user.repository.UserRepository;
import com.fruitmachine.backend.workorder.repository.WorkOrderRepository;
import java.time.format.DateTimeFormatter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Issue #101: tells every WORK_ORDER_MANAGE holder why a due maintenance plan has no work order, or why the one it got is
 * unassigned (notification "PLAN_SKIPPED"). Runs after the generation committed, in a transaction of its own: a failure is logged
 * and never undoes the generation.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MaintenancePlanNotifier {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final MaintenancePlanRepository plans;
    private final WorkOrderRepository workOrders;
    private final NotificationRepository notifications;
    private final UserRepository users;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void on(MaintenancePlanSkippedEvent event) {
        try {
            send(event);
        } catch (RuntimeException ex) {
            log.error("Notification about maintenance plan {} ({}) could not be created", event.planId(), event.note(), ex);
        }
    }

    void send(MaintenancePlanSkippedEvent event) {
        var plan = plans.findDetailsById(event.planId()).orElse(null);
        if (plan == null) return;
        String machine = plan.getMachine().getCode();
        String occurrence = DATE.format(event.occurrence());
        String title = MaintenancePlanGenerator.ASSIGNEE_NOT_VALID.equals(event.note())
                ? "Lịch bảo trì “" + plan.getTitle() + "” tạo phiếu chưa có người làm"
                : "Lịch bảo trì “" + plan.getTitle() + "” không tạo được phiếu";
        String message = "Máy " + machine + ", lần " + occurrence + ": " + reason(event.note());
        for (var userId : workOrders.findManagerIds()) {
            var row = new Notification();
            row.setUser(users.getReferenceById(userId));
            row.setWorkOrderId(event.workOrderId());
            row.setTitle(truncate(title, 255));
            row.setMessage(truncate(message, 1000));
            row.setSeverity(AlertSeverity.WARNING);
            notifications.save(row);
        }
        notifications.flush();
    }

    /** Vietnamese UI text of a generation note. */
    static String reason(String note) {
        return switch (note) {
            case MaintenancePlanGenerator.MACHINE_INACTIVE -> "máy đang Ngừng hoạt động nên không tạo phiếu; bật lại máy để lịch chạy tiếp.";
            case MaintenancePlanGenerator.PLAN_HAS_OPEN_WORK_ORDER ->
                    "phiếu của lần trước chưa xong nên chưa tạo phiếu mới; hoàn tất hoặc hủy phiếu đó.";
            case MaintenancePlanGenerator.ASSIGNEE_NOT_VALID ->
                    "người làm mặc định không còn hợp lệ (bị khóa hoặc mất quyền) hoặc chưa chọn, phiếu chưa được giao; hãy phân công và sửa người làm mặc định của lịch.";
            default -> note;
        };
    }

    private static String truncate(String text, int max) {
        return text == null ? null : text.length() > max ? text.substring(0, max) : text;
    }
}
