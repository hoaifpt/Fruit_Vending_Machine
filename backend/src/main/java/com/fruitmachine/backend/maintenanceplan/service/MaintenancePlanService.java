package com.fruitmachine.backend.maintenanceplan.service;

import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.maintenanceplan.enums.RepeatUnit;
import java.util.Set;
import org.springframework.data.domain.Sort;
import com.fruitmachine.backend.common.request.PageQuery;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fruitmachine.backend.audit.entity.AuditLog;
import com.fruitmachine.backend.audit.repository.AuditLogRepository;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.common.request.TimeRange;
import com.fruitmachine.backend.common.time.BusinessCalendar;
import com.fruitmachine.backend.machine.enums.MachineStatus;
import com.fruitmachine.backend.machine.repository.MachineRepository;
import com.fruitmachine.backend.maintenanceplan.dto.*;
import com.fruitmachine.backend.maintenanceplan.entity.MaintenancePlan;
import com.fruitmachine.backend.maintenanceplan.repository.MaintenancePlanRepository;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.security.user.AuthenticatedUser;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.user.repository.UserRepository;
import com.fruitmachine.backend.workorder.dto.WorkOrderResponse;
import com.fruitmachine.backend.workorder.enums.WorkOrderPriority;
import com.fruitmachine.backend.workorder.repository.WorkOrderRepository;
import com.fruitmachine.backend.workorder.service.WorkOrderService;
import jakarta.persistence.EntityManager;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/** Maintenance plans (issue #70 §2): CRUD without delete, every change audited; upcoming view; generate-now. */
@Service
@Validated
@RequiredArgsConstructor
public class MaintenancePlanService {
    public static final String STALE_VERSION = "STALE_VERSION";
    public static final String MACHINE_INACTIVE = "MACHINE_INACTIVE";
    public static final String ENTITY = "MAINTENANCE_PLAN";
    /** Issue #101: a plan needs a default assignee (create), which cannot be cleared (update). */
    public static final String DEFAULT_ASSIGNEE_REQUIRED = "DEFAULT_ASSIGNEE_REQUIRED";
    /** Issue #101: the default assignee may not receive the plan's work orders. */
    public static final String DEFAULT_ASSIGNEE_NOT_VALID = "DEFAULT_ASSIGNEE_NOT_VALID";
    static final int MAX_PAGE_SIZE = 100;

    private final MaintenancePlanRepository plans;
    private final MaintenancePlanGenerator generator;
    private final WorkOrderRepository workOrders;
    private final WorkOrderService workOrderService;
    private final MachineRepository machines;
    private final UserRepository users;
    private final com.fruitmachine.backend.audit.service.AuditWriter auditWriter;
    private final com.fruitmachine.backend.maintenanceplan.repository.MaintenancePlanChecklistItemRepository checklistTemplates;
    private final com.fruitmachine.backend.maintenanceplan.repository.MaintenancePlanTaskTemplateRepository taskTemplates;
    private final com.fruitmachine.backend.machine.repository.MachineSlotRepository slots;
    private final BusinessCalendar calendar;
    private final EntityManager entityManager;
    private final java.time.Clock clock;
    private final org.springframework.context.ApplicationEventPublisher events;

    @Transactional
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_MANAGE)
    public MaintenancePlanResponse create(@Valid CreateMaintenancePlanRequest request) {
        User actor = actor();
        var machine = machines.findById(request.machineId()).orElseThrow(() -> new ResourceNotFoundException("Machine not found"));
        if (machine.getStatus() == MachineStatus.INACTIVE) throw new ConflictException(MACHINE_INACTIVE + ": plans need an ACTIVE or MAINTENANCE machine");
        int lead = request.leadDays() == null ? 0 : request.leadDays();
        RepeatUnit unit = repeatUnit(request.repeatUnit());
        if (unit == null && request.intervalDays() == null) throw new BadRequestException("intervalDays or repeatUnit is required", Map.of("intervalDays", "required without repeatUnit"));
        int interval = unit != null ? unit.intervalDays() : request.intervalDays();
        requireLead(lead, unit, interval);
        LocalDate today = calendar.today();
        LocalDate first = request.firstDueDate() == null ? PlanSchedule.next(unit, interval, today) : request.firstDueDate();
        if (first.isBefore(today)) throw new BadRequestException("firstDueDate must be today or later (" + today + ", " + calendar.zone().getId() + ")");
        var plan = new MaintenancePlan();
        plan.setMachineId(machine.getId());
        plan.setTitle(request.title());
        plan.setInstructions(request.instructions());
        plan.setIntervalDays(interval);
        plan.setRepeatUnit(unit);
        plan.setLeadDays(lead);
        plan.setDueTime(request.dueTime() == null ? LocalTime.of(17, 0) : request.dueTime().withSecond(0).withNano(0));
        plan.setPriority(request.priority() == null ? WorkOrderPriority.NORMAL : request.priority());
        if (request.defaultAssigneeId() == null)
            throw new BadRequestException(DEFAULT_ASSIGNEE_REQUIRED + ": choose the Staff member who receives the plan's work orders");
        plan.setDefaultAssignee(assignee(request.defaultAssigneeId(), false));
        plan.setNextDueDate(first);
        plan.setCreatedBy(actor);
        plans.saveAndFlush(plan);
        entityManager.refresh(plan);
        audit(actor, plan, "MAINTENANCE_PLAN_CREATED", null, snapshot(plan));
        // Issue #164 (PLAN-1): the templates are saved before the immediate generation (after this transaction).
        if (request.checklist() != null) applyChecklist(actor, plan, request.checklist(), false);
        if (request.tasks() != null) applyTasks(actor, plan, request.tasks(), false);
        changed(plan.getId());
        return response(plan.getId());
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_MANAGE)
    public MaintenancePlanResponse update(UUID id, @Valid UpdateMaintenancePlanRequest request) {
        User actor = actor();
        MaintenancePlan plan = lock(id);
        if (!plan.getVersion().equals(request.version())) throw new ConflictException(STALE_VERSION + ": the plan was changed meanwhile; reload it");
        ObjectNode before = snapshot(plan);
        if (request.title() != null) {
            if (request.title().isBlank()) throw new BadRequestException("title must not be blank");
            plan.setTitle(request.title().strip());
        }
        if (request.instructions() != null) plan.setInstructions(request.instructions().isBlank() ? null : request.instructions().strip());
        // Issue #128: a calendar unit sets intervalDays; intervalDays alone goes back to every N days.
        if (request.repeatUnit() != null) {
            RepeatUnit unit = repeatUnit(request.repeatUnit());
            plan.setRepeatUnit(unit);
            plan.setIntervalDays(unit.intervalDays());
        } else if (request.intervalDays() != null) {
            plan.setRepeatUnit(null);
            plan.setIntervalDays(request.intervalDays());
        }
        if (request.leadDays() != null) plan.setLeadDays(request.leadDays());
        requireLead(plan.getLeadDays(), plan.getRepeatUnit(), plan.getIntervalDays());
        if (request.dueTime() != null) plan.setDueTime(request.dueTime().withSecond(0).withNano(0));
        if (request.priority() != null) plan.setPriority(request.priority());
        if (Boolean.TRUE.equals(request.clearDefaultAssignee()))
            throw new BadRequestException(DEFAULT_ASSIGNEE_REQUIRED + ": the default assignee can be changed, not cleared");
        if (request.defaultAssigneeId() != null) plan.setDefaultAssignee(assignee(request.defaultAssigneeId(), !taskTemplates.findByPlan(id).isEmpty()));
        if (request.nextDueDate() != null) {
            if (request.nextDueDate().isBefore(calendar.today())) throw new BadRequestException("nextDueDate must be today or later");
            plan.setNextDueDate(request.nextDueDate());
        }
        ObjectNode after = snapshot(plan);
        if (!after.equals(before)) {
            plans.flush();
            audit(actor, plan, "MAINTENANCE_PLAN_UPDATED", before, after);
        }
        // Issue #164 (PLAN-1): null = unchanged, [] = clear.
        if (request.checklist() != null) applyChecklist(actor, plan, request.checklist(), true);
        if (request.tasks() != null) applyTasks(actor, plan, request.tasks(), true);
        changed(id);
        return response(id);
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_MANAGE)
    public MaintenancePlanResponse setActive(UUID id, boolean active) {
        User actor = actor();
        MaintenancePlan plan = lock(id);
        if (plan.isActive() == active) return response(id);
        ObjectNode before = snapshot(plan);
        plan.setActive(active);
        // Issue #164 (RUN-6): re-activated after its due date: the next date of its cadence from today on; no past occurrence is generated.
        if (active && plan.getNextDueDate().isBefore(calendar.today()))
            plan.setNextDueDate(PlanSchedule.firstOnOrAfter(plan, plan.getNextDueDate(), calendar.today()));
        plans.flush();
        audit(actor, plan, active ? "MAINTENANCE_PLAN_ACTIVATED" : "MAINTENANCE_PLAN_DEACTIVATED", before, snapshot(plan));
        changed(id);
        return response(id);
    }

    /** Issue #82: replaces the checklist template; work orders already generated keep their own checklist. Audited. */
    @Transactional
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_MANAGE)
    public MaintenancePlanResponse replaceChecklist(UUID id, @Valid com.fruitmachine.backend.workorder.evidence.dto.ReplacePlanChecklistRequest request) {
        User actor = actor();
        MaintenancePlan plan = lock(id);
        applyChecklist(actor, plan, request.items(), true);
        changed(id);
        return response(id);
    }

    /**
     * Replaces the checklist template, audited when it changes. Issue #164 (PLAN-1): with {@code toOpenWorkOrders}, also copied into this plan's
     * generated work orders not checked in yet (OPEN, ASSIGNED, ACCEPTED) that have no checklist item yet.
     */
    private void applyChecklist(User actor, MaintenancePlan plan, java.util.List<com.fruitmachine.backend.workorder.evidence.dto.ChecklistItemInput> items,
            boolean toOpenWorkOrders) {
        UUID id = plan.getId();
        var before = checklistSnapshot(id);
        checklistTemplates.deleteByPlan(id);
        int position = 1;
        for (var input : items) {
            var item = new com.fruitmachine.backend.maintenanceplan.entity.MaintenancePlanChecklistItem();
            item.setPlanId(id);
            item.setPosition(position++);
            item.setLabel(input.label());
            item.setRequired(input.isRequired());
            item.setPhotoRequired(input.isPhotoRequired());
            checklistTemplates.save(item);
        }
        checklistTemplates.flush();
        var after = checklistSnapshot(id);
        if (!after.equals(before)) audit(actor, plan, "MAINTENANCE_PLAN_CHECKLIST_UPDATED", before, after);
        if (toOpenWorkOrders && !items.isEmpty()) generator.copyChecklistToWaiting(id);
    }

    /**
     * Issue #93: replaces the task templates (slots of the plan's machine, one per slot and type); work orders already generated keep
     * their tasks. Audited (MAINTENANCE_PLAN_TASKS_UPDATED) when they change.
     */
    @Transactional
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_MANAGE)
    public MaintenancePlanResponse replaceTasks(UUID id, @Valid com.fruitmachine.backend.workorder.task.dto.ReplacePlanTasksRequest request) {
        User actor = actor();
        MaintenancePlan plan = lock(id);
        applyTasks(actor, plan, request.tasks(), true);
        changed(id);
        return response(id);
    }

    /** Replaces the task templates (PUT …/tasks rules), audited; issue #164 (PLAN-1): like {@link #applyChecklist} for waiting work orders. */
    private void applyTasks(User actor, MaintenancePlan plan, java.util.List<com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskInput> tasks,
            boolean toOpenWorkOrders) {
        UUID id = plan.getId();
        var seen = new java.util.HashSet<String>();
        int index = 0;
        for (var input : tasks) {
            // Issue #168 (FLOW-4e): plans make MAINTENANCE work orders.
            com.fruitmachine.backend.workorder.task.service.TaskTypes.require(com.fruitmachine.backend.workorder.enums.WorkOrderType.MAINTENANCE, input.type(),
                    "tasks[" + index++ + "].type");
            if (slots.findByIdAndMachineId(input.slotId(), plan.getMachineId()).isEmpty())
                throw new BadRequestException("slotId must be a slot of the plan's machine");
            com.fruitmachine.backend.workorder.task.service.WorkOrderTaskService.requireUsable(input);
            if (!seen.add(input.slotId() + "/" + input.type())) throw new BadRequestException("one task per slot and type");
        }
        // Issue #101: column work needs a default assignee who may operate the columns.
        if (!tasks.isEmpty() && plan.getDefaultAssignee() != null && !generator.canReceive(plan.getDefaultAssignee().getId(), true))
            throw new BadRequestException(DEFAULT_ASSIGNEE_NOT_VALID + ": a plan with tasks needs a default assignee holding MAINTENANCE_COMMAND_EXECUTE; "
                    + "change the default assignee first");
        var before = tasksSnapshot(id);
        taskTemplates.deleteByPlan(id);
        for (var input : tasks) {
            var template = new com.fruitmachine.backend.maintenanceplan.entity.MaintenancePlanTaskTemplate();
            template.setPlanId(id);
            template.setMachineId(plan.getMachineId());
            template.setSlotId(input.slotId());
            template.setType(input.type());
            template.setReasonHint(input.reasonHint());
            template.setInstructions(input.instructions());
            taskTemplates.save(template);
        }
        taskTemplates.flush();
        var after = tasksSnapshot(id);
        if (!after.equals(before)) audit(actor, plan, "MAINTENANCE_PLAN_TASKS_UPDATED", before, after);
        if (toOpenWorkOrders && !tasks.isEmpty()) generator.copyTasksToWaiting(id);
    }

    private ObjectNode tasksSnapshot(UUID planId) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        var items = node.putArray("tasks");
        for (var t : taskTemplates.findByPlan(planId))
            items.addObject().put("slotId", t.getSlotId().toString()).put("type", t.getType().name()).put("instructions", t.getInstructions());
        return node;
    }

    private ObjectNode checklistSnapshot(UUID planId) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        var items = node.putArray("checklist");
        for (var i : checklistTemplates.findByPlanIdOrderByPosition(planId))
            items.addObject().put("label", i.getLabel()).put("required", i.isRequired()).put("photoRequired", i.isPhotoRequired());
        return node;
    }

    /** The current occurrence now, regardless of lead days; 409 for an inactive plan or while a work order of the plan is unfinished. */
    @Transactional
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_MANAGE)
    public WorkOrderResponse generateNow(UUID id) {
        MaintenancePlan plan = lock(id);
        var order = generator.generateNow(plan);
        return workOrderService.get(order.getId());
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_READ)
    public MaintenancePlanPageResponse list(UUID machineId, Boolean active, int page, int size) {
        TimeRange.checkPage(page, size, MAX_PAGE_SIZE);
        var result = plans.search(machineId, active, PageRequest.of(page, size));
        return new MaintenancePlanPageResponse(responses(result.getContent()), page, size, result.getTotalElements(), result.getTotalPages());
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_READ)
    public MaintenancePlanResponse get(UUID id) {
        return response(id);
    }

    /** Issue #101: the plan after a change and its generation, for the caller of the change (MAINTENANCE_PLAN_MANAGE, READ not needed). */
    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_MANAGE)
    public MaintenancePlanResponse afterChange(UUID id) {
        return response(id);
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_READ)
    public PlanWorkOrderPageResponse workOrders(UUID id, int page, int size, String sort) {
        var pageable = PageQuery.of(page, size, sort, "scheduledFor,desc", Set.of("scheduledFor", "dueAt", "createdAt", "status"),
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
        plans.findById(id).orElseThrow(MaintenancePlanService::missing);
        var result = workOrders.findByPlan(id, pageable);
        return new PlanWorkOrderPageResponse(result.getContent().stream().map(w -> new PlanWorkOrderResponse(w.getId(), w.getCode(), w.getStatus().name(), w.getScheduledFor(),
                w.getDueAt(), w.getAssignee() == null ? null : new MaintenancePlanResponse.PlanUser(w.getAssignee().getId(), w.getAssignee().getFullName()),
                w.getCompletedAt(), w.getCancelledAt())).toList(), page, size, result.getTotalElements(), result.getTotalPages());
    }

    /** Active plans due within {@code days} (1..90; overdue ones included), with their unfinished work orders, by date. */
    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_MAINTENANCE_PLAN_READ)
    public List<MaintenancePlanResponse> upcoming(int days, UUID machineId) {
        if (days < 1 || days > 90) throw new BadRequestException("days must be between 1 and 90");
        return responses(plans.findUpcoming(calendar.today().plusDays(days), machineId));
    }

    // ---- helpers ----

    private MaintenancePlanResponse response(UUID id) {
        return responses(List.of(plans.findDetailsById(id).orElseThrow(MaintenancePlanService::missing))).getFirst();
    }

    private List<MaintenancePlanResponse> responses(List<MaintenancePlan> page) {
        if (page.isEmpty()) return List.of();
        Map<UUID, WorkOrderRepository.PlanWorkOrder> open = workOrders.findUnfinishedByPlanIds(page.stream().map(MaintenancePlan::getId).toList()).stream()
                .collect(Collectors.toMap(WorkOrderRepository.PlanWorkOrder::getPlanId, Function.identity(), (a, b) -> a));
        LocalDate today = calendar.today();
        Map<UUID, List<PlanChecklistItemResponse>> checklists = checklistTemplates.findByPlanIds(page.stream().map(MaintenancePlan::getId).toList()).stream()
                .collect(Collectors.groupingBy(com.fruitmachine.backend.maintenanceplan.entity.MaintenancePlanChecklistItem::getPlanId, Collectors.mapping(
                        i -> new PlanChecklistItemResponse(i.getId(), i.getPosition(), i.getLabel(), i.isRequired(), i.isPhotoRequired()), Collectors.toList())));
        Map<UUID, String> slotCodes = new java.util.HashMap<>();
        Map<UUID, List<MaintenancePlanResponse.PlanTaskResponse>> planTasks = taskTemplates.findByPlanIds(page.stream().map(MaintenancePlan::getId).toList()).stream()
                .collect(Collectors.groupingBy(com.fruitmachine.backend.maintenanceplan.entity.MaintenancePlanTaskTemplate::getPlanId, Collectors.mapping(
                        t -> new MaintenancePlanResponse.PlanTaskResponse(t.getId(), t.getSlotId(),
                                slotCodes.computeIfAbsent(t.getSlotId(), s -> slots.findById(s).map(x -> x.getSlotCode()).orElse(null)), t.getType(), t.getReasonHint(), t.getInstructions()),
                        Collectors.toList())));
        java.time.Instant now = java.time.Instant.now(clock);
        return page.stream().map(p -> {
            var current = open.get(p.getId());
            boolean withTasks = planTasks.containsKey(p.getId());
            boolean needsAssignee = p.getDefaultAssignee() == null || !generator.canReceive(p.getDefaultAssignee().getId(), withTasks);
            java.time.Instant generationAt = !p.isActive() || current != null ? null
                    : MaintenancePlanGenerator.isDue(p.getNextDueDate(), p.getLeadDays(), today) ? now
                    : calendar.dayStart(p.getNextDueDate().minusDays(p.getLeadDays()));
            return new MaintenancePlanResponse(p.getId(), p.getMachineId(), p.getMachine().getCode(), p.getMachine().getName(), p.getTitle(),
                    p.getInstructions(), p.getIntervalDays(), p.getRepeatUnit(), p.getLeadDays(), p.getDueTime(), p.getPriority(), user(p.getDefaultAssignee()),
                    p.getNextDueDate(), p.isActive(), p.getNextDueDate().isBefore(today) && current == null,
                    current == null ? null : new MaintenancePlanResponse.PlanWorkOrder(current.getId(), current.getCode(), current.getStatus()),
                    p.getLastCompletedAt(), user(p.getCreatedBy()), checklists.getOrDefault(p.getId(), List.of()),
                    planTasks.getOrDefault(p.getId(), List.of()), needsAssignee, generationAt, p.getLastGenerationNote(), p.getLastGenerationAt(), null,
                    p.getVersion(), p.getCreatedAt(), p.getUpdatedAt());
        }).toList();
    }

    private static MaintenancePlanResponse.PlanUser user(User user) {
        return user == null ? null : new MaintenancePlanResponse.PlanUser(user.getId(), user.getFullName());
    }

    private MaintenancePlan lock(UUID id) {
        return plans.findForUpdateById(id).orElseThrow(MaintenancePlanService::missing);
    }

    private static void requireLead(int lead, RepeatUnit unit, int interval) {
        if (unit != null && lead > unit.maxLeadDays())
            throw new BadRequestException("leadDays is too large for a " + unit + " plan", Map.of("leadDays", "at most " + unit.maxLeadDays() + " for " + unit));
        if (unit == null && lead >= interval)
            throw new BadRequestException("leadDays must be smaller than intervalDays", Map.of("leadDays", "smaller than intervalDays"));
    }

    private static RepeatUnit repeatUnit(String value) {
        if (value == null) return null;
        try {
            return RepeatUnit.valueOf(value.strip().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("Unknown repeatUnit", Map.of("repeatUnit", "DAILY, WEEKLY, MONTHLY or YEARLY"));
        }
    }

    /** Issue #101: an ACTIVE user with WORK_ORDER_EXECUTE, and MAINTENANCE_COMMAND_EXECUTE when the plan has tasks. */
    private User assignee(UUID userId, boolean withTasks) {
        if (!generator.canReceive(userId, withTasks))
            throw new BadRequestException(DEFAULT_ASSIGNEE_NOT_VALID + ": defaultAssigneeId must be an ACTIVE user holding WORK_ORDER_EXECUTE"
                    + (withTasks ? " and MAINTENANCE_COMMAND_EXECUTE (the plan has tasks)" : ""));
        return users.getReferenceById(userId);
    }

    private static ObjectNode snapshot(MaintenancePlan plan) {
        return JsonNodeFactory.instance.objectNode().put("title", plan.getTitle()).put("instructions", plan.getInstructions())
                .put("intervalDays", plan.getIntervalDays()).put("repeatUnit", plan.getRepeatUnit() == null ? null : plan.getRepeatUnit().name()).put("leadDays", plan.getLeadDays()).put("dueTime", plan.getDueTime().toString())
                .put("priority", plan.getPriority().name())
                .put("defaultAssigneeId", plan.getDefaultAssignee() == null ? null : plan.getDefaultAssignee().getId().toString())
                .put("nextDueDate", plan.getNextDueDate().toString()).put("active", plan.isActive());
    }

    private void audit(User actor, MaintenancePlan plan, String action, ObjectNode before, ObjectNode after) {
        auditWriter.writeAs(actor, action, ENTITY, plan.getId(), before, after, false);
    }

    /** Issue #189: open plan screens reload. */
    private void changed(UUID planId) {
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.MAINTENANCE_PLAN, planId, null));
    }

    private User actor() {
        UUID id = ((AuthenticatedUser) SecurityContextHolder.getContext().getAuthentication().getPrincipal()).getId();
        return users.findById(id).orElseThrow(() -> new ResourceNotFoundException("Actor not found"));
    }

    private static ResourceNotFoundException missing() {
        return new ResourceNotFoundException("Maintenance plan not found");
    }
}
