package com.fruitmachine.backend.realtime.service;

import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.KioskCredentialRevokedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.realtime.event.UserSessionsEndedEvent;
import com.fruitmachine.backend.realtime.websocket.RealtimeSessions;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * After the commit, before the other listeners (they send MQTT messages or call payOS and would delay it). Only queues; whatever fails here
 * never reaches the business code.
 */
@Slf4j
@RequiredArgsConstructor
public class RealtimeEventListener {
    private final RealtimeBroadcaster broadcaster;
    private final RealtimeSessions sessions;

    @Order(Ordered.HIGHEST_PRECEDENCE)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void on(DataChangedEvent event) {
        try {
            broadcaster.enqueue(event);
            var catalog = catalogChange(event);
            if (catalog != null) broadcaster.enqueue(catalog);
        } catch (RuntimeException ex) {
            log.warn("Realtime change of {} not queued: {}", event.topic(), ex.getClass().getSimpleName());
        }
    }

    /** Issue #187: stock, gates, status and connection of a machine decide what its kiosk may sell. The machine is the id, so two machines never coalesce. */
    private static DataChangedEvent catalogChange(DataChangedEvent event) {
        return switch (event.topic()) {
            case INVENTORY, MACHINE -> DataChangedEvent.of(RealtimeTopic.CATALOG, event.machineId(), event.machineId());
            default -> null;
        };
    }

    @Order(Ordered.HIGHEST_PRECEDENCE)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void on(KioskCredentialRevokedEvent event) {
        try {
            sessions.endKiosk(event.credentialId());
        } catch (RuntimeException ex) {
            log.warn("Realtime connections of kiosk credential {} not closed: {}", event.credentialId(), ex.getClass().getSimpleName());
        }
    }

    @Order(Ordered.HIGHEST_PRECEDENCE)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void on(UserSessionsEndedEvent event) {
        try {
            sessions.endUser(event.userId());
        } catch (RuntimeException ex) {
            log.warn("Realtime connections of user {} not closed: {}", event.userId(), ex.getClass().getSimpleName());
        }
    }

    @Order(Ordered.HIGHEST_PRECEDENCE)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void on(com.fruitmachine.backend.realtime.event.SessionsReplacedEvent event) {
        try {
            sessions.endReplaced(event.sessionIds());
        } catch (RuntimeException ex) {
            log.warn("Realtime connections of the replaced sessions of user {} not closed: {}", event.userId(), ex.getClass().getSimpleName());
        }
    }
}
