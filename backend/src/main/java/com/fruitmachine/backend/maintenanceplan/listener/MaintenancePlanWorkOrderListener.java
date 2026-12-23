package com.fruitmachine.backend.maintenanceplan.listener;

import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.common.time.BusinessCalendar;
import com.fruitmachine.backend.maintenanceplan.entity.MaintenancePlan;
import com.fruitmachine.backend.maintenanceplan.event.MaintenancePlanSkippedEvent;
import com.fruitmachine.backend.maintenanceplan.service.MaintenancePlanGenerator;
import com.fruitmachine.backend.maintenanceplan.repository.MaintenancePlanRepository;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.event.WorkOrderCancelledEvent;
import com.fruitmachine.backend.workorder.event.WorkOrderCompletedEvent;
import com.fruitmachine.backend.workorder.repository.WorkOrderRepository;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Next due date (issue #70 §4), after the work order committed, in a transaction of its own; never throws into the work order flow.
 * Completed: completion date (business zone) + interval, last_completed_at set. Cancelled (issue #134, X5): the date is kept; the plan
 * notes OCCURRENCE_CANCELLED and the managers are told once (re-create with generate-now, or move the date). A later date the Admin already set is kept. Deactivated plans are updated too (history stays consistent).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MaintenancePlanWorkOrderListener {
    private final WorkOrderRepository workOrders;
    private final MaintenancePlanRepository plans;
    private final BusinessCalendar calendar;
    private final java.time.Clock clock;
    private final org.springframework.context.ApplicationEventPublisher events;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onCompleted(WorkOrderCompletedEvent event) {
        try {
            WorkOrder order = workOrders.findById(event.workOrderId()).orElse(null);
            if (order == null || order.getMaintenancePlanId() == null || order.getCompletedAt() == null) return;
            MaintenancePlan plan = plans.findForUpdateById(order.getMaintenancePlanId()).orElseThrow();
            plan.setLastCompletedAt(order.getCompletedAt());
            // Issue #164 (RUN-7): the occurrence just done + one period (the completion day for a work order made by hand), never before today.
            java.time.LocalDate base = order.getScheduledFor() != null ? order.getScheduledFor() : calendar.dayOf(order.getCompletedAt());
            java.time.LocalDate next = com.fruitmachine.backend.maintenanceplan.service.PlanSchedule.next(plan, base);
            java.time.LocalDate today = calendar.today(clock.instant());
            advance(plan, next.isBefore(today) ? today : next);
            changed(plan);
        } catch (RuntimeException ex) {
            log.error("Next due date after work order {} could not be computed", event.workOrderId(), ex);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onCancelled(WorkOrderCancelledEvent event) {
        try {
            WorkOrder order = workOrders.findById(event.workOrderId()).orElse(null);
            if (order == null || order.getMaintenancePlanId() == null || order.getScheduledFor() == null) return;
            MaintenancePlan plan = plans.findForUpdateById(order.getMaintenancePlanId()).orElseThrow();
            plans.recordGeneration(plan.getId(), MaintenancePlanGenerator.OCCURRENCE_CANCELLED, clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS),
                    order.getScheduledFor());
            changed(plan);
            events.publishEvent(new MaintenancePlanSkippedEvent(plan.getId(), MaintenancePlanGenerator.OCCURRENCE_CANCELLED, order.getScheduledFor(), order.getId()));
        } catch (RuntimeException ex) {
            log.error("Plan note after cancelled work order {} could not be recorded", event.workOrderId(), ex);
        }
    }

    /** Issue #189: open plan screens reload. */
    private void changed(MaintenancePlan plan) {
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.MAINTENANCE_PLAN, plan.getId(), null));
    }

    private void advance(MaintenancePlan plan, LocalDate computed) {
        if (computed.isAfter(plan.getNextDueDate())) plan.setNextDueDate(computed);
        plans.flush();
    }
}
