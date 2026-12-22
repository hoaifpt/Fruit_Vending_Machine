package com.fruitmachine.backend.notification.entity;

import com.fruitmachine.backend.alert.entity.Alert;
import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.common.entity.CreatedEntity;
import com.fruitmachine.backend.notification.enums.NotificationTargetType;
import com.fruitmachine.backend.notification.enums.NotificationType;
import com.fruitmachine.backend.user.entity.User;
import jakarta.persistence.*;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A portal notification for one user (issue #58). Issue #106: type, target and an optional dedupe key (one row per user and key).
 * Rows are written by NotificationPublisher only.
 */
@Entity
@Table(name = "notifications")
@Getter
@Setter
@NoArgsConstructor
public class Notification extends CreatedEntity {
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "alert_id")
    private Alert alert;

    /** Issue #66: the work order this notification is about; with an alert, the work order of the worker it was sent to (#106). */
    @Column(name = "work_order_id")
    private java.util.UUID workOrderId;

    @Column(name = "title", length = 255, nullable = false)
    private String title;

    @Column(name = "message", length = 1000)
    private String message;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "severity", length = 16, nullable = false)
    private AlertSeverity severity;

    @Column(name = "read_at", columnDefinition = "timestamptz")
    private Instant readAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "type", length = 32, nullable = false)
    private NotificationType type;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "target_type", length = 24)
    private NotificationTargetType targetType;

    @Column(name = "target_id")
    private java.util.UUID targetId;

    @Column(name = "dedupe_key", length = 160)
    private String dedupeKey;
}
