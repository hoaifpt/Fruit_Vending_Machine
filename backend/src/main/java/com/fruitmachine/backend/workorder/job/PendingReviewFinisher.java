package com.fruitmachine.backend.workorder.job;

import com.fruitmachine.backend.workorder.service.WorkOrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Issue #109: the review step is gone, so work orders still waiting for a review when this version starts are finished with the effects of
 * a check-out (alerts resolved, plan and restock follow-up, machine back to ACTIVE). Each in its own transaction; a failure is logged and
 * retried at the next start. Running it again finds nothing.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PendingReviewFinisher implements ApplicationRunner {
    private final WorkOrderService service;

    @Override
    public void run(ApplicationArguments args) {
        finishAll();
    }

    /** @return work orders finished */
    public int finishAll() {
        int finished = 0;
        var waiting = service.pendingReviewIds();
        for (var id : waiting) {
            try {
                if (service.finishPendingReview(id)) finished++;
            } catch (RuntimeException ex) {
                log.error("Work order {} waiting for review could not be finished", id, ex);
            }
        }
        if (!waiting.isEmpty()) log.info("Review step removed: {} of {} work orders waiting for review were finished", finished, waiting.size());
        return finished;
    }
}
