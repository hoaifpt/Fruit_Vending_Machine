package com.fruitmachine.backend.maintenanceplan.service;

import com.fruitmachine.backend.common.time.BusinessCalendar;
import com.fruitmachine.backend.maintenanceplan.dto.CreateMaintenancePlanRequest;
import com.fruitmachine.backend.maintenanceplan.dto.MaintenancePlanResponse;
import com.fruitmachine.backend.maintenanceplan.dto.UpdateMaintenancePlanRequest;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * Issue #101: create, update and activate of a maintenance plan, followed in the same request — after the plan change committed —
 * by the generation of its current occurrence when it is due, so the Admin sees the work order at once instead of after the hourly
 * job (which stays as the safety net). The generation is the job's own step (idempotent, its own transaction); its outcome is in
 * {@code generatedWorkOrder} and in the plan's lastGenerationNote. Not transactional on purpose: each call commits before the next.
 */
@Service
@RequiredArgsConstructor
public class MaintenancePlanCommands {
    private final MaintenancePlanService plans;
    private final com.fruitmachine.backend.maintenanceplan.repository.MaintenancePlanRepository repository;
    private final MaintenancePlanGenerator generator;
    private final BusinessCalendar calendar;

    public MaintenancePlanResponse create(CreateMaintenancePlanRequest request) {
        var created = plans.create(request);
        return generateIfDue(created.id());
    }

    /** Generates only when what decides the schedule changed: nextDueDate, leadDays, active or the default assignee. */
    public MaintenancePlanResponse update(UUID id, UpdateMaintenancePlanRequest request) {
        var before = schedule(id);
        var after = plans.update(id, request);
        return before != null && !before.equals(Schedule.of(after)) ? generateIfDue(id) : after;
    }

    public MaintenancePlanResponse setActive(UUID id, boolean active) {
        var before = schedule(id);
        var after = plans.setActive(id, active);
        return active && before != null && !before.active() ? generateIfDue(id) : after;
    }

    /** What decides the schedule; read through the repository, so the caller needs MAINTENANCE_PLAN_MANAGE only (checked by the service). */
    record Schedule(java.time.LocalDate nextDueDate, int leadDays, boolean active, UUID assigneeId) {
        static Schedule of(MaintenancePlanResponse plan) {
            return new Schedule(plan.nextDueDate(), plan.leadDays(), plan.active(), plan.defaultAssignee() == null ? null : plan.defaultAssignee().id());
        }
    }

    /** null when the plan does not exist (the service answers 404). */
    private Schedule schedule(UUID id) {
        return repository.findById(id).map(p -> new Schedule(p.getNextDueDate(), p.getLeadDays(), p.isActive(),
                p.getDefaultAssignee() == null ? null : p.getDefaultAssignee().getId())).orElse(null);
    }

    /** Runs the occurrence's generation and answers with the plan as it is now (note, current work order) plus what was created. */
    private MaintenancePlanResponse generateIfDue(UUID id) {
        var order = generator.generateIfDue(id, calendar.today()).workOrder();
        var fresh = plans.afterChange(id);
        return order == null ? fresh : fresh.withGenerated(new MaintenancePlanResponse.PlanWorkOrder(order.getId(), order.getCode(), order.getStatus().name()));
    }
}
