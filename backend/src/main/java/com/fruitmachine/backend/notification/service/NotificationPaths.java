package com.fruitmachine.backend.notification.service;

import com.fruitmachine.backend.alert.enums.AlertType;
import com.fruitmachine.backend.notification.entity.Notification;
import com.fruitmachine.backend.notification.enums.NotificationType;

/**
 * Issue #106: the web page a notification opens, for the reader's role: a WORK_ORDER_MANAGE holder gets the Admin page, anyone else the
 * Staff page. null when that role has no page for it. Computed on every read, so a role change shows on the next call.
 */
final class NotificationPaths {
    private NotificationPaths() {
    }

    static String of(Notification n, boolean manager) {
        if (n.getType() == NotificationType.WORK_ORDER_UNASSIGNED && !manager) return "/admin/my-work";
        if (n.getTargetType() == null || n.getTargetId() == null) return null;
        return switch (n.getTargetType()) {
            case WORK_ORDER -> workOrder(n.getTargetId(), manager);
            case MAINTENANCE_COMMAND -> n.getWorkOrderId() == null ? null : workOrder(n.getWorkOrderId(), manager);
            case ALERT -> {
                if (!manager) yield n.getWorkOrderId() == null ? null : workOrder(n.getWorkOrderId(), false);
                yield n.getAlert() != null && n.getAlert().getType() == AlertType.LOW_STOCK
                        ? "/admin/tickets/new?machineId=" + n.getAlert().getMachine().getId() + "&from=low-stock&alertId=" + n.getTargetId() : "/admin/alerts/" + n.getTargetId();
            }
            case MACHINE -> "/admin/machines/" + n.getTargetId();
            case CUSTOMER_REPORT -> manager ? "/admin/customer-reports/" + n.getTargetId() : null;
            case PAYMENT -> manager ? "/admin/refunds?paymentId=" + n.getTargetId() : null;
            case ORDER -> manager ? "/admin/orders/" + n.getTargetId() : null;
            case MAINTENANCE_PLAN -> manager ? "/admin/maintenance-schedules/" + n.getTargetId() : null;
        };
    }

    private static String workOrder(java.util.UUID id, boolean manager) {
        return (manager ? "/admin/tickets/" : "/admin/my-work/") + id;
    }
}
