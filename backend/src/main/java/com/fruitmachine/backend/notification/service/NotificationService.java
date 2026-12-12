package com.fruitmachine.backend.notification.service;

import com.fruitmachine.backend.alert.entity.Alert;
import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.alert.enums.AlertType;
import com.fruitmachine.backend.alert.repository.AlertRepository;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.common.request.TimeRange;
import com.fruitmachine.backend.notification.dto.MarkedReadResponse;
import com.fruitmachine.backend.notification.dto.NotificationPageResponse;
import com.fruitmachine.backend.notification.dto.NotificationResponse;
import com.fruitmachine.backend.notification.dto.UnreadCountResponse;
import com.fruitmachine.backend.notification.entity.Notification;
import com.fruitmachine.backend.notification.enums.NotificationTargetType;
import com.fruitmachine.backend.notification.enums.NotificationType;
import com.fruitmachine.backend.notification.repository.NotificationRepository;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.security.user.AuthenticatedUser;
import com.fruitmachine.backend.workorder.enums.WorkOrderStatus;
import com.fruitmachine.backend.workorder.enums.WorkOrderType;
import com.fruitmachine.backend.workorder.repository.WorkOrderRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Portal notifications (issue #58), created by NotificationPublisher (issue #106).
 * Users read and mark only their own notifications: any other id is 404, whoever owns it.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {
    public static final int MAX_PAGE_SIZE = 100;

    private final NotificationRepository notifications;
    private final NotificationPublisher publisher;
    private final AlertRepository alerts;
    private final WorkOrderRepository workOrders;
    private final Clock clock;

    /**
     * A new alert, called after it committed: to the ALERT_NOTIFY holders and, when it is CRITICAL, to the assignee of every IN_PROGRESS
     * work order on that machine (issue #106), or, when it is LOW_STOCK, to the assignee of every unfinished RESTOCK work order of that machine (issue
     * #110), opening that work order. Once per alert and user.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int notifyAlert(UUID alertId) {
        var alert = alerts.findDetailsById(alertId).orElse(null);
        if (alert == null) return 0;
        String machine = alert.getMachine().getCode();
        String title = alert.getType() == AlertType.LOW_STOCK && alert.getSlot() != null
                ? "Ngăn " + alert.getSlot().getSlotCode() + " máy " + machine + " sắp hết hàng" : alert.getTitle();
        int created = publisher.write(alertRequest(alert, title).toHoldersOf(Permissions.ALERT_NOTIFY));
        if (alert.getSeverity() == AlertSeverity.CRITICAL)
            for (var order : workOrders.findByMachineIdAndStatusAndAssigneeNotNull(alert.getMachine().getId(), WorkOrderStatus.IN_PROGRESS))
                created += publisher.write(alertRequest(alert, title).to(order.getAssignee().getId()).workOrder(order.getId()));
        // Issue #110: whoever is about to restock this machine hears that another slot needs it.
        if (alert.getType() == AlertType.LOW_STOCK)
            for (var order : workOrders.findByMachineIdAndTypeAndStatusInAndAssigneeNotNull(alert.getMachine().getId(), WorkOrderType.RESTOCK, WorkOrderStatus.UNFINISHED))
                created += publisher.write(alertRequest(alert, title).to(order.getAssignee().getId()).workOrder(order.getId()));
        log.debug("Alert {} notified {} user(s)", alertId, created);
        return created;
    }

    private static NotificationRequest alertRequest(Alert alert, String title) {
        return NotificationRequest.of(NotificationType.ALERT, title, alert.getMessage()).severity(alert.getSeverity())
                .target(NotificationTargetType.ALERT, alert.getId()).alert(alert.getId()).dedupe("ALERT:" + alert.getId());
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.IS_USER)
    public NotificationPageResponse mine(boolean unreadOnly, List<NotificationType> types, int page, int size) {
        TimeRange.checkPage(page, size, MAX_PAGE_SIZE);
        var result = notifications.findOwn(currentUser(), unreadOnly, types == null || types.isEmpty(),
                types == null || types.isEmpty() ? List.of(NotificationType.SYSTEM) : types,
                PageRequest.of(page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))));
        boolean manager = SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                .anyMatch(a -> Permissions.WORK_ORDER_MANAGE.equals(a.getAuthority()));
        return new NotificationPageResponse(result.getContent().stream().map(n -> toResponse(n, manager)).toList(), page, size,
                result.getTotalElements(), result.getTotalPages());
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.IS_USER)
    public UnreadCountResponse unreadCount() {
        return new UnreadCountResponse(notifications.countUnread(currentUser()));
    }

    /** Idempotent: an already read notification stays as it is. */
    @Transactional
    @PreAuthorize(Permissions.IS_USER)
    public MarkedReadResponse markRead(UUID id) {
        UUID user = currentUser();
        int marked = notifications.markRead(id, user, now());
        if (marked == 0 && !notifications.existsOwn(id, user)) throw new ResourceNotFoundException("Notification not found");
        return new MarkedReadResponse(marked);
    }

    @Transactional
    @PreAuthorize(Permissions.IS_USER)
    public MarkedReadResponse markAllRead() {
        return new MarkedReadResponse(notifications.markAllRead(currentUser(), now()));
    }

    private static NotificationResponse toResponse(Notification n, boolean manager) {
        return new NotificationResponse(n.getId(), n.getAlert() == null ? null : n.getAlert().getId(), n.getWorkOrderId(), n.getTitle(), n.getMessage(), n.getSeverity(),
                n.getReadAt() != null, n.getReadAt(), n.getCreatedAt(), n.getType(), n.getTargetType(), n.getTargetId(), NotificationPaths.of(n, manager));
    }

    private static UUID currentUser() {
        return ((AuthenticatedUser) SecurityContextHolder.getContext().getAuthentication().getPrincipal()).getId();
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
