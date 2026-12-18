package com.fruitmachine.backend.notification.dto;

import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.notification.enums.NotificationTargetType;
import com.fruitmachine.backend.notification.enums.NotificationType;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "One portal notification of the signed-in user.")
public record NotificationResponse(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Notification UUID.") UUID id,
        @Schema(description = "Alert that caused it; open it with GET /api/v1/alerts/{id} (needs ALERT_READ).", types = {"string", "null"}, format = "uuid") UUID alertId,
        @Schema(description = "Issue #66: work order it is about; open it with GET /api/v1/work-orders/{id}.", types = {"string", "null"}, format = "uuid") UUID workOrderId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Title (copied from the alert or the work order).") String title,
        @Schema(description = "Message (copied from the alert).", types = {"string", "null"}) String message,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "INFO, WARNING or CRITICAL.") AlertSeverity severity,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "True once read.") boolean read,
        @Schema(description = "When it was marked read, UTC; null while unread.", types = {"string", "null"}, format = "date-time") Instant readAt,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Creation instant, UTC.") Instant createdAt,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Issue #106: what happened. SYSTEM: a row from before types existed.") NotificationType type,
        @Schema(description = "Issue #106: what targetId identifies.", types = {"string", "null"}) NotificationTargetType targetType,
        @Schema(description = "Issue #106: id of the target.", types = {"string", "null"}, format = "uuid") UUID targetId,
        @Schema(description = "Issue #106: web page to open, for the reader's role: holders of WORK_ORDER_MANAGE get the Admin page, others the Staff page. "
                + "null when that role has no page for it (then only mark it read).", types = {"string", "null"},
                example = "/admin/tickets/5f0c7a52-3a0e-4b6e-9a53-0f1f6f3f2b11") String actionPath,
        @Schema(description = "Issue #162: the linked work order now (null without one).", types = {"string", "null"}, example = "WO-20261216-SRCW") String workOrderCode,
        @Schema(description = "Issue #162.", types = {"string", "null"}) com.fruitmachine.backend.workorder.enums.WorkOrderType workOrderType,
        @Schema(description = "Issue #162.", types = {"string", "null"}) String workOrderTitle,
        @Schema(description = "Issue #162.", types = {"string", "null"}) com.fruitmachine.backend.workorder.enums.WorkOrderStatus workOrderStatus,
        @Schema(description = "Issue #162: who has the work order now; null when unassigned.", types = {"string", "null"}) String assigneeName) {
    /** Issue #162: the current values of a linked work order. */
    public record LinkedWorkOrder(String code, com.fruitmachine.backend.workorder.enums.WorkOrderType type, String title,
            com.fruitmachine.backend.workorder.enums.WorkOrderStatus status, String assigneeName) { }
}
