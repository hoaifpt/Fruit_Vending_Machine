package com.fruitmachine.backend.maintenanceplan.service;

import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.notification.service.NotificationPublisher;
import com.fruitmachine.backend.notification.service.NotificationRequest;
import com.fruitmachine.backend.notification.enums.NotificationTargetType;
import com.fruitmachine.backend.notification.enums.NotificationType;
import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.maintenanceplan.event.MaintenancePlanSkippedEvent;
import com.fruitmachine.backend.maintenanceplan.repository.MaintenancePlanRepository;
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
    private final NotificationPublisher publisher;
    private final com.fruitmachine.backend.workorder.repository.WorkOrderRepository workOrders;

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
        if (MaintenancePlanGenerator.OCCURRENCE_CANCELLED.equals(event.note())) {
            // Issue #134 (X5): told once, at the cancellation; the scheduled run that meets the cancelled occurrence is quiet.
            String code = event.workOrderId() == null ? "" : workOrders.findById(event.workOrderId()).map(w -> w.getCode() + " ").orElse("");
            publisher.write(NotificationRequest.of(NotificationType.PLAN_SKIPPED, "Phiếu " + code + " của lịch “" + plan.getTitle() + "” đã bị hủy",
                            "Phiếu " + code + " của lịch " + plan.getTitle() + " (kỳ " + occurrence + ", máy " + machine + ") đã bị hủy; bấm Tạo phiếu ngay để tạo lại "
                                    + "hoặc sửa ngày bảo trì kế tiếp.")
                    .toHoldersOf(Permissions.WORK_ORDER_MANAGE).severity(AlertSeverity.WARNING).workOrder(event.workOrderId())
                    .target(NotificationTargetType.MAINTENANCE_PLAN, plan.getId())
                    .dedupe("PLAN_SKIPPED:" + plan.getId() + ":" + event.occurrence() + ":" + event.note() + ":" + event.workOrderId()));
            return;
        }
        // Issue #106: once per plan, occurrence and reason.
        publisher.write(NotificationRequest.of(NotificationType.PLAN_SKIPPED, "Lịch bảo trì “" + plan.getTitle() + "” không tạo được phiếu",
                        "Máy " + machine + ", lần " + occurrence + ": " + reason(event.note()))
                .toHoldersOf(Permissions.WORK_ORDER_MANAGE).severity(AlertSeverity.WARNING).workOrder(event.workOrderId())
                .target(NotificationTargetType.MAINTENANCE_PLAN, plan.getId())
                .dedupe("PLAN_SKIPPED:" + plan.getId() + ":" + event.occurrence() + ":" + event.note()));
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
}
