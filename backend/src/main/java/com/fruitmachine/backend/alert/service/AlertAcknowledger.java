package com.fruitmachine.backend.alert.service;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fruitmachine.backend.alert.entity.Alert;
import com.fruitmachine.backend.alert.enums.AlertStatus;
import com.fruitmachine.backend.alert.repository.AlertRepository;
import com.fruitmachine.backend.audit.service.AuditActions;
import com.fruitmachine.backend.audit.service.AuditWriter;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.user.entity.User;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Issue #197 (ALERT-1): the one place an alert becomes ACKNOWLEDGED: by hand, or because its work order has someone to do it. */
@Component
@RequiredArgsConstructor
public class AlertAcknowledger {
    private final AlertRepository alerts;
    private final AuditWriter audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    /**
     * OPEN -> ACKNOWLEDGED by {@code person}, with audit and realtime. ACKNOWLEDGED and RESOLVED alerts are not changed.
     *
     * @param alert locked by the caller
     * @param byCaller the person makes this request themself (its address is audited)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean acknowledge(Alert alert, User person, boolean byCaller) {
        if (alert.getStatus() != AlertStatus.OPEN) return false;
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        alert.setStatus(AlertStatus.ACKNOWLEDGED);
        alert.setAcknowledgedAt(alert.getTriggeredAt() != null && now.isBefore(alert.getTriggeredAt()) ? alert.getTriggeredAt() : now);
        alert.setAcknowledgedBy(person);
        alerts.flush();
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.ALERT, alert.getId(), alert.getMachine().getId()));
        audit.writeAs(person, AuditActions.ALERT_ACKNOWLEDGED, AuditActions.ALERT, alert.getId(),
                JsonNodeFactory.instance.objectNode().put("status", AlertStatus.OPEN.name()), snapshot(alert), byCaller);
        return true;
    }

    static ObjectNode snapshot(Alert alert) {
        return JsonNodeFactory.instance.objectNode().put("status", alert.getStatus().name()).put("type", alert.getType().name())
                .put("machineId", alert.getMachine().getId().toString()).put("slotId", alert.getSlotId() == null ? null : alert.getSlotId().toString());
    }
}
