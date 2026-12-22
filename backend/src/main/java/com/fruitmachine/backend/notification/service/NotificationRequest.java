package com.fruitmachine.backend.notification.service;

import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.notification.enums.NotificationTargetType;
import com.fruitmachine.backend.notification.enums.NotificationType;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Issue #106: one notification event for NotificationPublisher: type, text, recipients (users and / or holders of a permission), the
 * target and an optional dedupe key (sent once per user and key). The actor is never notified of their own action.
 */
public final class NotificationRequest {
    private static final int DEDUPE_MAX = 160;

    private final NotificationType type;
    private final String title;
    private String message;
    private final Set<UUID> users = new LinkedHashSet<>();
    private final Set<String> permissions = new LinkedHashSet<>();
    private AlertSeverity severity = AlertSeverity.INFO;
    private NotificationTargetType targetType;
    private UUID targetId;
    private UUID alertId;
    private UUID workOrderId;
    private String dedupeKey;
    private UUID actorId;

    private NotificationRequest(NotificationType type, String title, String message) {
        this.type = type;
        this.title = title;
        this.message = message;
    }

    public static NotificationRequest of(NotificationType type, String title, String message) {
        return new NotificationRequest(type, title, message);
    }

    /** A null user is ignored (e.g. an unassigned work order). */
    public NotificationRequest to(UUID userId) {
        if (userId != null) users.add(userId);
        return this;
    }

    public NotificationRequest to(Collection<UUID> userIds) {
        userIds.forEach(this::to);
        return this;
    }

    /** Every ACTIVE user holding the permission, looked up when the notification is written. */
    public NotificationRequest toHoldersOf(String permission) {
        permissions.add(permission);
        return this;
    }

    public NotificationRequest severity(AlertSeverity severity) {
        this.severity = severity;
        return this;
    }

    public NotificationRequest target(NotificationTargetType type, UUID id) {
        this.targetType = type;
        this.targetId = id;
        return this;
    }

    public NotificationRequest alert(UUID alertId) {
        this.alertId = alertId;
        return this;
    }

    /** The work order behind it; opens the work order when the target itself has no screen (command, alert of a worker). */
    public NotificationRequest workOrder(UUID workOrderId) {
        this.workOrderId = workOrderId;
        return this;
    }

    public NotificationRequest dedupe(String key) {
        if (key.length() > DEDUPE_MAX) throw new IllegalArgumentException("Dedupe key longer than " + DEDUPE_MAX + " characters");
        this.dedupeKey = key;
        return this;
    }

    /** Issue #164: one more sentence at the end of the message. */
    public NotificationRequest appendMessage(String more) {
        this.message = message == null ? more.strip() : message + more;
        return this;
    }

    public NotificationRequest actor(UUID actorId) {
        this.actorId = actorId;
        return this;
    }

    public NotificationType type() { return type; }
    public String title() { return title; }
    public String message() { return message; }
    public Set<UUID> users() { return users; }
    public Set<String> permissions() { return permissions; }
    public AlertSeverity severity() { return severity; }
    public NotificationTargetType targetType() { return targetType; }
    public UUID targetId() { return targetId; }
    public UUID alertId() { return alertId; }
    public UUID workOrderId() { return workOrderId; }
    public String dedupeKey() { return dedupeKey; }
    public UUID actorId() { return actorId; }

    /** For logs: no text, which may quote a customer. */
    @Override
    public String toString() {
        return type + " " + targetType + " " + targetId;
    }
}
