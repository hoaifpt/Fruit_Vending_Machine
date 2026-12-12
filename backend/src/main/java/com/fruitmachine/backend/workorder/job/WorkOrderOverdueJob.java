package com.fruitmachine.backend.workorder.job;

import com.fruitmachine.backend.workorder.service.WorkOrderService;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Unfinished work orders past their due time are announced once each (app.work-order.overdue, every 5 minutes). Issue #106: the same tick
 * tells each assignee once that their work order is due within app.work-order.due-soon-before (2 h).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WorkOrderOverdueJob {
    private static final int BATCH = 100;
    private final WorkOrderService service;
    @org.springframework.beans.factory.annotation.Value("${app.work-order.due-soon-before:PT2H}")
    private java.time.Duration dueSoonBefore = java.time.Duration.ofHours(2);

    /** @return how many work orders were announced as overdue */
    public int runOnce(Instant now) {
        int marked = 0;
        for (var id : service.overdueIds(now, BATCH)) {
            try {
                if (service.markOverdue(id, now)) marked++;
            } catch (RuntimeException ex) {
                log.warn("Overdue check of work order {} failed", id, ex);
            }
        }
        return marked;
    }

    /** Issue #106: @return work orders due within due-soon-before (each assignee is told once per due time) */
    public int announceDueSoon(Instant now) {
        try {
            return service.announceDueSoon(now, dueSoonBefore);
        } catch (RuntimeException ex) {
            log.warn("Due-soon check failed", ex);
            return 0;
        }
    }

    /** The schedule only; tests call {@link #runOnce} directly with a controlled time. */
    @Component
    @RequiredArgsConstructor
    @ConditionalOnProperty(name = "app.work-order.overdue.enabled", havingValue = "true", matchIfMissing = true)
    static class Tick {
        private final WorkOrderOverdueJob job;
        private final Clock clock;

        @Scheduled(fixedDelayString = "${app.work-order.overdue.interval:PT5M}", initialDelayString = "${app.work-order.overdue.interval:PT5M}")
        public void run() {
            Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
            job.runOnce(now);
            job.announceDueSoon(now);
        }
    }
}
