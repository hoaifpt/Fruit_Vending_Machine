package com.fruitmachine.backend.notification.service;

import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.notification.repository.NotificationRepository;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Issue #106: the one way portal notifications are created. {@link #publish} writes after the caller's transaction committed (at once
 * without one), in a transaction of its own; nothing is sent when the caller rolls back, and a failure here is logged and never undoes
 * the action that caused it. Recipients: the named users and the holders of the named permissions, ACTIVE only, without the actor; one
 * row per user and dedupe key.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationPublisher {
    static final int TITLE_MAX = 255;
    static final int MESSAGE_MAX = 1000;

    private final NotificationRepository notifications;
    private final Clock clock;
    private final ObjectProvider<NotificationPublisher> self;
    private final org.springframework.context.ApplicationEventPublisher events;

    public void publish(NotificationRequest request) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    writeSafely(request);
                }
            });
        } else {
            writeSafely(request);
        }
    }

    private void writeSafely(NotificationRequest request) {
        try {
            self.getObject().writeInNewTransaction(request);
        } catch (RuntimeException ex) {
            log.error("Notification {} could not be created", request, ex);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void writeInNewTransaction(NotificationRequest request) {
        write(request);
    }

    /** Writes now, in the caller's transaction: for listeners that already run after the commit, in a transaction of their own. @return rows written */
    @Transactional(propagation = Propagation.MANDATORY)
    public int write(NotificationRequest request) {
        Set<UUID> recipients = new LinkedHashSet<>();
        if (!request.users().isEmpty()) recipients.addAll(notifications.findActive(request.users()));
        if (!request.permissions().isEmpty()) recipients.addAll(notifications.findActiveHolders(request.permissions()));
        // The person who acted does not need to be told what they just did.
        recipients.remove(request.actorId());
        var at = clock.instant().truncatedTo(ChronoUnit.MICROS);
        // Issue #183: only who really got a row is told; no id, because every receiver has a row of their own.
        Set<UUID> told = new java.util.HashSet<>();
        for (UUID userId : recipients)
            if (notifications.insert(userId, request.alertId(), request.workOrderId(), truncate(request.title(), TITLE_MAX),
                    truncate(request.message(), MESSAGE_MAX), request.severity().name(), request.type().name(),
                    request.targetType() == null ? null : request.targetType().name(), request.targetId(), request.dedupeKey(), at) > 0) told.add(userId);
        if (!told.isEmpty()) events.publishEvent(DataChangedEvent.notification(null, told));
        log.debug("Notification {}: {} row(s) written", request, told.size());
        return told.size();
    }

    private static String truncate(String text, int max) {
        return text == null || text.length() <= max ? text : text.substring(0, max);
    }
}
