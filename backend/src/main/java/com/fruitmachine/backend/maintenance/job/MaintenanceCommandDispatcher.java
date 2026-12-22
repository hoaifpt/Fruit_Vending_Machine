package com.fruitmachine.backend.maintenance.job;

import com.fruitmachine.backend.maintenance.event.MaintenanceCommandRequestedEvent;
import com.fruitmachine.backend.maintenance.event.MaintenanceStepReadyEvent;
import com.fruitmachine.backend.maintenance.service.MaintenanceCommandService;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Triggers only (like DispenseDispatcher): first delivery after the creating commit, then a 1 s tick for re-sends and timeouts. */
@Slf4j
@Component
@RequiredArgsConstructor
public class MaintenanceCommandDispatcher {
    private static final int BATCH = 50;
    private final MaintenanceCommandService service;
    private final Clock clock;
    private final ObjectProvider<TaskScheduler> scheduler;
    @Value("${app.maintenance-command.dispatcher.enabled:true}")
    private boolean scheduled;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRequested(MaintenanceCommandRequestedEvent event) {
        send(event.commandId(), "First delivery");
    }

    /**
     * Issue #174: the next step of a command goes out as soon as the machine completed the previous one; a step with a hold (FEED_ONE's close)
     * is scheduled for its due time. The 1 s tick re-sends it if this does not happen (e.g. after a restart). Tests (dispatcher disabled) call
     * MaintenanceCommandService.expireOrResend themselves for a delayed step.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onStepReady(MaintenanceStepReadyEvent event) {
        if (!event.dueAt().isAfter(clock.instant())) {
            send(event.commandId(), "Next step");
            return;
        }
        TaskScheduler tasks = scheduled ? scheduler.getIfAvailable() : null;
        if (tasks != null) tasks.schedule(() -> send(event.commandId(), "Delayed step"), event.dueAt());
    }

    private void send(java.util.UUID commandId, String what) {
        try {
            service.send(commandId);
        } catch (RuntimeException ex) {
            log.warn("{} of maintenance command {} failed; the dispatcher will retry", what, commandId, ex);
        }
    }

    @Component
    @RequiredArgsConstructor
    @ConditionalOnProperty(name = "app.maintenance-command.dispatcher.enabled", havingValue = "true", matchIfMissing = true)
    static class Tick {
        private final MaintenanceCommandService service;

        @Scheduled(fixedDelayString = "${app.maintenance-command.dispatcher.interval:PT1S}")
        public void run() {
            for (var id : service.openCommandIds(BATCH)) {
                try {
                    service.expireOrResend(id);
                } catch (RuntimeException ex) {
                    log.warn("Maintenance dispatcher failed for command {}", id, ex);
                }
            }
        }
    }
}
