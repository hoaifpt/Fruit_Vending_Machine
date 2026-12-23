package com.fruitmachine.backend.maintenanceplan.service;

import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.time.BusinessCalendar;
import com.fruitmachine.backend.machine.enums.MachineStatus;
import com.fruitmachine.backend.machine.repository.MachineRepository;
import com.fruitmachine.backend.maintenanceplan.entity.MaintenancePlan;
import com.fruitmachine.backend.maintenanceplan.event.MaintenancePlanSkippedEvent;
import com.fruitmachine.backend.maintenanceplan.repository.MaintenancePlanRepository;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.enums.WorkOrderStatus;
import com.fruitmachine.backend.workorder.repository.WorkOrderRepository;
import com.fruitmachine.backend.workorder.service.WorkOrderService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates the work order of one plan occurrence (issue #70 §3) under the plan's row lock: MAINTENANCE, source SCHEDULE, due at the
 * plan's due time on next_due_date (business zone), assigned to the default assignee while that user may still execute work orders.
 * Missed runs never flood: only the current next_due_date gets a work order (its due time may already be past: 4.3 overdue fires).
 * Issue #82: the plan's checklist template is copied into the new work order.
 * Issue #101: every attempt on a due occurrence stores its outcome on the plan (GENERATED, ASSIGNEE_NOT_VALID, MACHINE_INACTIVE,
 * PLAN_HAS_OPEN_WORK_ORDER, OCCURRENCE_ALREADY_GENERATED); a skip (machine INACTIVE, previous work order unfinished) is announced to
 * the WORK_ORDER_MANAGE holders once per occurrence; an unassigned work order is announced to them as SYSTEM_CREATED with the reason. While the occurrence's own work order is unfinished nothing is recorded: the plan
 * is simply generated.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MaintenancePlanGenerator {
    public static final String PLAN_INACTIVE = "MAINTENANCE_PLAN_INACTIVE";
    public static final String PLAN_HAS_OPEN_WORK_ORDER = "PLAN_HAS_OPEN_WORK_ORDER";
    public static final String MACHINE_INACTIVE = "MACHINE_INACTIVE";
    public static final String OCCURRENCE_EXISTS = "OCCURRENCE_ALREADY_GENERATED";
    /** Issue #101 notes (maintenance_plans.last_generation_note, V33). */
    public static final String GENERATED = "GENERATED";
    public static final String ASSIGNEE_NOT_VALID = "ASSIGNEE_NOT_VALID";
    /**
     * Issue #134 (X5): the occurrence's work order was cancelled. The plan keeps its date; the scheduled run does not generate it again (the
     * managers were told at the cancellation), generate-now does.
     */
    public static final String OCCURRENCE_CANCELLED = "OCCURRENCE_CANCELLED";
    /**
     * Notes announced to the managers as PLAN_SKIPPED (once per occurrence). ASSIGNEE_NOT_VALID is not: its work order is announced
     * to them as SYSTEM_CREATED, with the reason (WorkOrderNotifier), so they are told once.
     */
    static final Set<String> ANNOUNCED = Set.of(MACHINE_INACTIVE, PLAN_HAS_OPEN_WORK_ORDER);

    public enum Result { CREATED, NOT_DUE, SKIPPED }

    /** Outcome of one attempt; {@code workOrder} is the work order created (CREATED only). */
    public record Generation(Result result, WorkOrder workOrder) {
        static Generation of(Result result) {
            return new Generation(result, null);
        }
    }

    private final MaintenancePlanRepository plans;
    private final WorkOrderRepository workOrders;
    private final WorkOrderService workOrderService;
    private final MachineRepository machines;
    private final BusinessCalendar calendar;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final com.fruitmachine.backend.workorder.evidence.service.ChecklistService checklists;
    private final com.fruitmachine.backend.maintenanceplan.repository.MaintenancePlanTaskTemplateRepository taskTemplates;
    private final org.springframework.beans.factory.ObjectProvider<com.fruitmachine.backend.workorder.task.service.WorkOrderTaskService> tasks;

    /** Issue #164 (PLAN-1): the plan's work orders not checked in yet (OPEN, ASSIGNED, ACCEPTED). */
    private java.util.List<com.fruitmachine.backend.workorder.entity.WorkOrder> waiting(UUID planId) {
        return workOrders.findByPlanAndStatusIn(planId, java.util.EnumSet.of(WorkOrderStatus.OPEN, WorkOrderStatus.ASSIGNED, WorkOrderStatus.ACCEPTED));
    }

    /** Issue #164 (PLAN-1): the checklist template into this plan's waiting work orders that have none yet. */
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void copyChecklistToWaiting(UUID planId) {
        for (var order : waiting(planId)) if (!checklists.hasItems(order.getId())) checklists.copyFromPlan(planId, order.getId());
    }

    /** Issue #164 (PLAN-1): the task templates into this plan's waiting work orders that have no task yet. */
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void copyTasksToWaiting(UUID planId) {
        var service = tasks.getObject();
        for (var order : waiting(planId)) if (!service.hasTasks(order.getId())) service.copyFromPlan(planId, order);
    }

    /**
     * Scheduler step for one plan, and the immediate generation after a plan change (issue #101), in its own transaction; a plan
     * that is not (or no longer) due is left alone.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Generation generateIfDue(UUID planId, LocalDate today) {
        MaintenancePlan plan = plans.findForUpdateById(planId).orElse(null);
        if (plan == null || !plan.isActive()) return Generation.of(Result.SKIPPED);
        if (!isDue(plan.getNextDueDate(), plan.getLeadDays(), today)) return Generation.of(Result.NOT_DUE);
        if (currentOccurrenceInProgress(plan)) return Generation.of(Result.SKIPPED);
        String reason = blocked(plan);
        if (reason == null && workOrders.existsByMaintenancePlanIdAndScheduledForAndStatus(plan.getId(), plan.getNextDueDate(), WorkOrderStatus.CANCELLED))
            reason = OCCURRENCE_CANCELLED;
        if (reason != null) {
            record(plan, reason, null);
            return Generation.of(Result.SKIPPED);
        }
        return new Generation(Result.CREATED, create(plan));
    }

    /** generate-now: the current occurrence regardless of lead days, also a cancelled one (issue #134); the caller's transaction; refusals are 409. */
    @Transactional(propagation = Propagation.MANDATORY)
    public WorkOrder generateNow(MaintenancePlan plan) {
        if (!plan.isActive()) throw new ConflictException(PLAN_INACTIVE + ": activate the plan first");
        String reason = blocked(plan);
        if (reason != null) throw new ConflictException(reason + ": " + message(reason, plan));
        return create(plan);
    }

    /** The occurrence on {@code nextDue} is generated from {@code nextDue - leadDays} on (business-zone dates). */
    public static boolean isDue(LocalDate nextDue, int leadDays, LocalDate today) {
        return !nextDue.minusDays(leadDays).isAfter(today);
    }

    /** When the occurrence's work order is due: {@code dueTime} on {@code date} in the business zone. */
    public static java.time.Instant dueAt(LocalDate date, java.time.LocalTime dueTime, java.time.ZoneId zone) {
        return date.atTime(dueTime).atZone(zone).toInstant();
    }

    /**
     * Issue #101: whether the user may receive the plan's work orders: an ACTIVE user with WORK_ORDER_EXECUTE, and with
     * MAINTENANCE_COMMAND_EXECUTE when the plan has task templates (column work, issue #93).
     */
    public boolean canReceive(UUID userId, boolean withTasks) {
        if (userId == null || !workOrders.canExecute(userId)) return false;
        return !withTasks || !workOrders.findUsersHolding(List.of(userId), Permissions.MAINTENANCE_COMMAND_EXECUTE).isEmpty();
    }

    /** The occurrence's own work order is still being worked on: generated already, nothing to attempt or record. */
    private boolean currentOccurrenceInProgress(MaintenancePlan plan) {
        return workOrders.existsByMaintenancePlanIdAndScheduledForAndStatusIn(plan.getId(), plan.getNextDueDate(), WorkOrderStatus.UNFINISHED);
    }

    private String blocked(MaintenancePlan plan) {
        if (machines.findById(plan.getMachineId()).map(m -> m.getStatus() == MachineStatus.INACTIVE).orElse(true)) return MACHINE_INACTIVE;
        if (workOrders.existsByMaintenancePlanIdAndStatusIn(plan.getId(), WorkOrderStatus.UNFINISHED)) return PLAN_HAS_OPEN_WORK_ORDER;
        // Issue #134: a cancelled work order no longer holds the occurrence.
        if (workOrders.existsByMaintenancePlanIdAndScheduledForAndStatusNot(plan.getId(), plan.getNextDueDate(), WorkOrderStatus.CANCELLED)) return OCCURRENCE_EXISTS;
        return null;
    }

    private static String message(String reason, MaintenancePlan plan) {
        return switch (reason) {
            case MACHINE_INACTIVE -> "the machine is INACTIVE";
            case PLAN_HAS_OPEN_WORK_ORDER -> "the plan's previous work order is not finished";
            case OCCURRENCE_EXISTS -> "the occurrence of " + plan.getNextDueDate() + " already has a work order";
            default -> reason;
        };
    }

    private WorkOrder create(MaintenancePlan plan) {
        var dueAt = dueAt(plan.getNextDueDate(), plan.getDueTime(), calendar.zone());
        UUID assignee = plan.getDefaultAssignee() == null ? null : plan.getDefaultAssignee().getId();
        // Issue #93: a work order with tasks goes only to someone who may operate the columns; issue #101: an assignee who is no
        // longer valid (inactive, permission removed) leaves the work order OPEN, and the managers are told why.
        boolean withTasks = !taskTemplates.findByPlan(plan.getId()).isEmpty();
        if (assignee != null && !canReceive(assignee, withTasks)) {
            log.warn("Maintenance plan {}: the default assignee may no longer receive its work orders; generated unassigned", plan.getId());
            assignee = null;
        }
        WorkOrder order = workOrderService.createScheduled(plan.getId(), plan.getNextDueDate(), plan.getMachineId(), plan.getTitle(), plan.getInstructions(),
                plan.getPriority(), dueAt, assignee);
        int items = checklists.copyFromPlan(plan.getId(), order.getId());
        tasks.getObject().copyFromPlan(plan.getId(), order);
        record(plan, order.getAssignee() == null ? ASSIGNEE_NOT_VALID : GENERATED, order.getId());
        log.info("Maintenance plan {} generated work order {} for {} ({} checklist items)", plan.getId(), order.getCode(), plan.getNextDueDate(), items);
        return order;
    }

    /** Stores the outcome; a note worth announcing is announced once per occurrence (a repeat of the same note is quiet). */
    private void record(MaintenancePlan plan, String note, UUID workOrderId) {
        boolean repeat = Objects.equals(note, plan.getLastGenerationNote()) && Objects.equals(plan.getNextDueDate(), plan.getLastGenerationFor());
        plans.recordGeneration(plan.getId(), note, Instant.now(clock).truncatedTo(ChronoUnit.MICROS), plan.getNextDueDate());
        // Issue #189: open plan screens reload; the hourly repeat of the same refusal is quiet.
        if (!repeat || workOrderId != null) events.publishEvent(DataChangedEvent.of(RealtimeTopic.MAINTENANCE_PLAN, plan.getId(), null));
        if (!repeat && ANNOUNCED.contains(note)) {
            log.info("Maintenance plan {}: occurrence {} {}", plan.getId(), plan.getNextDueDate(), note);
            events.publishEvent(new MaintenancePlanSkippedEvent(plan.getId(), note, plan.getNextDueDate(), workOrderId));
        }
    }
}
