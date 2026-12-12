package com.fruitmachine.backend.notification.repository;

import com.fruitmachine.backend.notification.entity.Notification;
import com.fruitmachine.backend.notification.enums.NotificationType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** A user's own notifications; every read and mark is scoped by user id. Uses ix_notifications_user_unread / ix_notifications_user_time. */
public interface NotificationRepository extends Repository<Notification, UUID> {
    /** Issue #106: {@code anyType} true = no type filter. The alert and its machine are fetched for the action path. */
    @Query(value = """
            select n from Notification n left join fetch n.alert a left join fetch a.machine
            where n.user.id = :userId and (:unreadOnly = false or n.readAt is null) and (:anyType = true or n.type in :types)""",
            countQuery = """
            select count(n) from Notification n
            where n.user.id = :userId and (:unreadOnly = false or n.readAt is null) and (:anyType = true or n.type in :types)""")
    Page<Notification> findOwn(@Param("userId") UUID userId, @Param("unreadOnly") boolean unreadOnly, @Param("anyType") boolean anyType,
            @Param("types") Collection<NotificationType> types, Pageable pageable);

    @Query("select count(n) from Notification n where n.user.id = :userId and n.readAt is null")
    long countUnread(@Param("userId") UUID userId);

    @Query("select count(n) > 0 from Notification n where n.id = :id and n.user.id = :userId")
    boolean existsOwn(@Param("id") UUID id, @Param("userId") UUID userId);

    @Modifying
    @Query(value = "UPDATE notifications SET read_at = GREATEST(:at, created_at) WHERE id = :id AND user_id = :userId AND read_at IS NULL", nativeQuery = true)
    int markRead(@Param("id") UUID id, @Param("userId") UUID userId, @Param("at") Instant at);

    @Modifying
    @Query(value = "UPDATE notifications SET read_at = GREATEST(:at, created_at) WHERE user_id = :userId AND read_at IS NULL", nativeQuery = true)
    int markAllRead(@Param("userId") UUID userId, @Param("at") Instant at);

    /** Issue #106: ACTIVE users holding any of {@code codes} through their roles. */
    @Query(value = """
            SELECT DISTINCT u.id FROM users u JOIN user_roles ur ON ur.user_id = u.id JOIN role_permissions rp ON rp.role_id = ur.role_id
            JOIN permissions p ON p.id = rp.permission_id WHERE u.status = 'ACTIVE' AND p.code IN (:codes)""", nativeQuery = true)
    List<UUID> findActiveHolders(@Param("codes") Collection<String> codes);

    /** Issue #106: those of {@code userIds} that are ACTIVE. */
    @Query(value = "SELECT u.id FROM users u WHERE u.status = 'ACTIVE' AND u.id IN (:userIds)", nativeQuery = true)
    List<UUID> findActive(@Param("userIds") Collection<UUID> userIds);

    /** Issue #106: one row; a repeat of (user, dedupe key) is ignored. @return 1 when written, 0 for a repeat */
    @Modifying
    @Query(value = """
            INSERT INTO notifications (user_id, alert_id, work_order_id, title, message, severity, type, target_type, target_id, dedupe_key, created_at)
            VALUES (:userId, :alertId, :workOrderId, :title, :message, :severity, :type, :targetType, :targetId, :dedupeKey, CAST(:at AS TIMESTAMPTZ))
            ON CONFLICT (user_id, dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING""", nativeQuery = true)
    int insert(@Param("userId") UUID userId, @Param("alertId") UUID alertId, @Param("workOrderId") UUID workOrderId, @Param("title") String title,
            @Param("message") String message, @Param("severity") String severity, @Param("type") String type, @Param("targetType") String targetType,
            @Param("targetId") UUID targetId, @Param("dedupeKey") String dedupeKey, @Param("at") Instant at);
}
