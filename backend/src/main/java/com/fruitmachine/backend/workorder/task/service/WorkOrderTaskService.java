package com.fruitmachine.backend.workorder.task.service;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fruitmachine.backend.alert.entity.Alert;
import com.fruitmachine.backend.alert.enums.AlertType;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.dispense.enums.DispenseStatus;
import com.fruitmachine.backend.dispense.repository.DispenseCommandRepository;
import com.fruitmachine.backend.inventory.entity.InventoryItem;
import com.fruitmachine.backend.inventory.enums.InventoryStatus;
import com.fruitmachine.backend.inventory.repository.InventoryItemRepository;
import com.fruitmachine.backend.machine.entity.Machine;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.machine.enums.MachineConnectivity;
import com.fruitmachine.backend.machine.enums.MachineStatus;
import com.fruitmachine.backend.machine.repository.MachineRepository;
import com.fruitmachine.backend.machine.repository.MachineSlotRepository;
import com.fruitmachine.backend.machine.service.ConnectivityEvaluator;
import com.fruitmachine.backend.maintenance.entity.MaintenanceCommand;
import com.fruitmachine.backend.maintenance.enums.MaintenanceCommandStatus;
import com.fruitmachine.backend.maintenance.enums.MaintenanceOperation;
import com.fruitmachine.backend.maintenance.repository.MaintenanceCommandRepository;
import com.fruitmachine.backend.maintenanceplan.entity.MaintenancePlanTaskTemplate;
import com.fruitmachine.backend.maintenanceplan.repository.MaintenancePlanTaskTemplateRepository;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.security.user.AuthenticatedUser;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.user.repository.UserRepository;
import com.fruitmachine.backend.workorder.dto.CompleteWorkOrderRequest;
import com.fruitmachine.backend.workorder.dto.CreateWorkOrderRequest;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.enums.WorkOrderEventType;
import com.fruitmachine.backend.workorder.enums.WorkOrderStatus;
import com.fruitmachine.backend.workorder.enums.WorkOrderType;
import com.fruitmachine.backend.workorder.event.WorkOrderNotice;
import com.fruitmachine.backend.workorder.repository.WorkOrderRepository;
import com.fruitmachine.backend.workorder.service.ColumnOperationGuard;
import com.fruitmachine.backend.workorder.service.WorkOrderCompletionCheck;
import com.fruitmachine.backend.workorder.service.WorkOrderCreationExtension;
import com.fruitmachine.backend.workorder.service.WorkOrderService;
import com.fruitmachine.backend.workorder.service.WorkOrderTaskHooks;
import com.fruitmachine.backend.workorder.task.dto.UpdateWorkOrderTaskRequest;
import com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskAddedResponse;
import com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskInput;
import com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskResponse;
import com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskSummary;
import com.fruitmachine.backend.workorder.task.entity.WorkOrderTask;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskStatus;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType;
import com.fruitmachine.backend.workorder.task.repository.WorkOrderTaskRepository;
import jakarta.validation.Valid;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.annotation.Order;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/**
 * Issue #93: tasks of a work order. Admin (WORK_ORDER_MANAGE) plans them while the work order is not finished and not waiting for review;
 * the assignee marks them done / skipped / reopened while it is IN_PROGRESS; the system adds defaults (alerts, restock suggestions,
 * plans) and completes them when their condition holds (TaskProgress). Submitting needs every task DONE or SKIPPED.
 * 409 / 400 messages start with a code: TASK_DUPLICATE, TASK_IN_USE, TASK_NOT_OPEN, TASK_NOT_REOPENABLE, TASK_CONDITION_NOT_MET,
 * TASKS_INCOMPLETE, ASSIGNEE_CANNOT_OPERATE, STALE_VERSION.
 */
@Slf4j
@Service
@Validated
@RequiredArgsConstructor
@Order(20)
public class WorkOrderTaskService implements WorkOrderTaskHooks, WorkOrderCreationExtension, WorkOrderCompletionCheck {
    public static final String TASK_DUPLICATE = "TASK_DUPLICATE";
    public static final String TASK_IN_USE = "TASK_IN_USE";
    public static final String TASK_NOT_OPEN = "TASK_NOT_OPEN";
    public static final String TASK_NOT_REOPENABLE = "TASK_NOT_REOPENABLE";
    public static final String TASK_CONDITION_NOT_MET = "TASK_CONDITION_NOT_MET";
    public static final String TASKS_INCOMPLETE = "TASKS_INCOMPLETE";
    public static final String ASSIGNEE_CANNOT_OPERATE = "ASSIGNEE_CANNOT_OPERATE";
    public static final String STALE_VERSION = "STALE_VERSION";
    static final Set<InventoryStatus> PHYSICAL = EnumSet.of(InventoryStatus.AVAILABLE, InventoryStatus.RESERVED, InventoryStatus.EXPIRED,
            InventoryStatus.DISPENSE_FAILED);
    static final Set<InventoryStatus> REMOVABLE = EnumSet.of(InventoryStatus.AVAILABLE, InventoryStatus.EXPIRED, InventoryStatus.DISPENSE_FAILED);
    private static final Set<DispenseStatus> DISPENSE_IN_FLIGHT = EnumSet.of(DispenseStatus.SENT, DispenseStatus.ACKNOWLEDGED);

    private final WorkOrderTaskRepository tasks;
    private final WorkOrderService workOrderService;
    private final WorkOrderRepository workOrders;
    private final MachineRepository machines;
    private final MachineSlotRepository slots;
    private final InventoryItemRepository items;
    private final MaintenanceCommandRepository commands;
    private final DispenseCommandRepository dispenseCommands;
    private final MaintenancePlanTaskTemplateRepository templates;
    private final ConnectivityEvaluator connectivity;
    private final UserRepository users;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final jakarta.persistence.EntityManager entityManager;

    // ---- planning (Admin) ----

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    public WorkOrderTaskAddedResponse add(UUID workOrderId, @Valid WorkOrderTaskInput input) {
        User actor = actor();
        WorkOrder order = workOrderService.lockForPlanning(workOrderId);
        WorkOrderTask task = addTask(order, input, actor);
        if (order.getStatus() == WorkOrderStatus.IN_PROGRESS)
            events.publishEvent(new WorkOrderNotice(order.getId(), WorkOrderNotice.Kind.TASK_ADDED, actor.getId()));
        WorkOrderTaskResponse view = view(order, tasks.findByWorkOrder(order.getId()).stream().filter(t -> t.getId().equals(task.getId())).toList()).getFirst();
        return new WorkOrderTaskAddedResponse(view, view.requiresEmptyColumn());
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    public WorkOrderTaskResponse update(UUID workOrderId, UUID taskId, @Valid UpdateWorkOrderTaskRequest request) {
        User actor = actor();
        WorkOrder order = workOrderService.lockForPlanning(workOrderId);
        WorkOrderTask task = lockTask(order, taskId);
        if (!task.getVersion().equals(request.version())) throw conflict(STALE_VERSION, "the task was changed meanwhile; reload it and try again");
        if (!java.util.Objects.equals(task.getInstructions(), request.instructions())) {
            ObjectNode details = details(task).put("from", task.getInstructions()).put("to", request.instructions());
            task.setInstructions(request.instructions());
            tasks.flush();
            workOrderService.recordTaskEvent(order, WorkOrderEventType.UPDATED, actor, null, details);
        }
        return single(order, task.getId());
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    public void delete(UUID workOrderId, UUID taskId) {
        User actor = actor();
        WorkOrder order = workOrderService.lockForPlanning(workOrderId);
        WorkOrderTask task = lockTask(order, taskId);
        if (task.getRemovedCount() > 0 || tasks.isReferenced(task.getId()))
            throw conflict(TASK_IN_USE, "bowls were removed or commands sent for this task; skip it instead");
        ObjectNode details = details(task);
        tasks.delete(task);
        tasks.flush();
        workOrderService.recordTaskEvent(order, WorkOrderEventType.TASK_REMOVED, actor, null, details);
    }

    // ---- execution (assignee) ----

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    public WorkOrderTaskResponse done(UUID workOrderId, UUID taskId) {
        User actor = actor();
        WorkOrder order = workOrderService.lockInProgress(workOrderId);
        requireAssignee(order, actor);
        WorkOrderTask task = lockTask(order, taskId);
        requireOpen(task);
        MachineSlot slot = slots.findById(task.getSlotId()).orElseThrow();
        Instant now = now();
        switch (task.getType()) {
            case REMOVE_DAMAGED -> { }
            case GATE_SERVICE -> {
                if (slot.isRefillGateOpen()) throw conflict(TASK_CONDITION_NOT_MET, "the refill gate of column " + slot.getSlotCode() + " is open; close it first");
            }
            default -> {
                var counts = tasks.countSlot(slot.getId(), now);
                if (!TaskConditions.met(task.getType(), counts, slot))
                    throw conflict(TASK_CONDITION_NOT_MET, TaskConditions.remaining(task.getType(), counts) + " bowl(s) of the task remain in column "
                            + slot.getSlotCode() + (slot.isColumnOpen() ? " (the column is open)" : "") + "; skip the task with a reason if they stay");
            }
        }
        task.setStatus(WorkOrderTaskStatus.DONE);
        task.setDoneAt(now);
        task.setDoneBy(actor);
        tasks.flush();
        workOrderService.recordTaskEvent(order, WorkOrderEventType.TASK_DONE, actor, null, details(task).put("automatic", false));
        return single(order, task.getId());
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    public WorkOrderTaskResponse skip(UUID workOrderId, UUID taskId, @Valid com.fruitmachine.backend.workorder.task.dto.SkipWorkOrderTaskRequest request) {
        User actor = actor();
        WorkOrder order = workOrderService.lockInProgress(workOrderId);
        requireAssignee(order, actor);
        WorkOrderTask task = lockTask(order, taskId);
        requireOpen(task);
        task.setStatus(WorkOrderTaskStatus.SKIPPED);
        task.setSkipReason(request.reason());
        tasks.flush();
        workOrderService.recordTaskEvent(order, WorkOrderEventType.TASK_SKIPPED, actor, request.reason(), details(task));
        return single(order, task.getId());
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    public WorkOrderTaskResponse reopen(UUID workOrderId, UUID taskId) {
        User actor = actor();
        WorkOrder order = workOrderService.lockInProgress(workOrderId);
        requireAssignee(order, actor);
        WorkOrderTask task = lockTask(order, taskId);
        boolean manuallyDone = task.getStatus() == WorkOrderTaskStatus.DONE && task.getDoneBy() != null;
        if (task.getStatus() != WorkOrderTaskStatus.SKIPPED && !manuallyDone)
            throw conflict(TASK_NOT_REOPENABLE, "only a SKIPPED task or one marked DONE by hand can be reopened (task is " + task.getStatus()
                    + (task.getStatus() == WorkOrderTaskStatus.DONE ? ", met automatically" : "") + ")");
        task.setStatus(WorkOrderTaskStatus.OPEN);
        task.setSkipReason(null);
        task.setDoneAt(null);
        task.setDoneBy(null);
        tasks.flush();
        workOrderService.recordTaskEvent(order, WorkOrderEventType.TASK_REOPENED, actor, null, details(task));
        return single(order, task.getId());
    }

    // ---- view ----

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_WORK_ORDER_READ_ASSIGNED)
    public List<WorkOrderTaskResponse> list(UUID workOrderId) {
        WorkOrder order = workOrderService.findVisible(workOrderId);
        return view(order, tasks.findByWorkOrder(order.getId()));
    }

    /** The task list of a work order for internal views (review), without a visibility check. */
    @Transactional(readOnly = true)
    public List<WorkOrderTaskResponse> listFor(WorkOrder order) {
        return view(order, tasks.findByWorkOrder(order.getId()));
    }

    // ---- hooks of the work order lifecycle ----

    @Override
    public void afterCreate(WorkOrder order, CreateWorkOrderRequest request) {
        if (request.tasks() == null || request.tasks().isEmpty()) return;
        User actor = actor();
        for (WorkOrderTaskInput input : request.tasks()) addTask(order, input, actor);
    }

    @Override
    public boolean supports(WorkOrderType type) {
        return true;
    }

    /** Submission (issue #82): every task DONE or SKIPPED (the skip reason is the variance the reviewer reads). */
    @Override
    public void check(WorkOrder order, CompleteWorkOrderRequest request) {
        Instant now = now();
        List<String> open = new ArrayList<>();
        for (WorkOrderTask task : tasks.findByWorkOrder(order.getId())) {
            if (task.getStatus() != WorkOrderTaskStatus.OPEN) continue;
            Long remaining = TaskConditions.remaining(task.getType(), tasks.countSlot(task.getSlotId(), now));
            open.add(task.getSlot().getSlotCode() + " " + task.getType() + (remaining == null ? "" : " (" + remaining + " remaining)"));
        }
        if (!open.isEmpty())
            throw conflict(TASKS_INCOMPLETE, "finish or skip (with a reason) every task first: " + String.join(", ", open));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void alertDefaults(WorkOrder order, Alert alert, User actor, boolean strict) {
        if (alert.getSlotId() == null) return;
        WorkOrderTaskType type = alert.getType() == AlertType.PRODUCT_EXPIRED ? WorkOrderTaskType.REMOVE_EXPIRED
                : alert.getType() == AlertType.DISPENSE_FAILED ? WorkOrderTaskType.REMOVE_JAMMED : null;
        if (type == null) return;
        if (!strict && !assigneeCanOperate(order)) {
            log.warn("Work order {}: default tasks for alert {} left out, the assignee cannot operate the machine", order.getCode(), alert.getId());
            return;
        }
        List<WorkOrderTaskType> wanted = new ArrayList<>(List.of(type));
        if (requiresEmptyColumn(type, physical(alert.getSlotId()), now())) wanted.add(WorkOrderTaskType.EMPTY_COLUMN);
        for (WorkOrderTaskType t : wanted)
            if (!tasks.existsByWorkOrderIdAndSlotIdAndType(order.getId(), alert.getSlotId(), t))
                addTask(order, new WorkOrderTaskInput(alert.getSlotId(), t, null), actor);
    }

    /** Issue #93: the plan's task templates, copied into a work order it generated (system, like the checklist). */
    @Transactional(propagation = Propagation.MANDATORY)
    public int copyFromPlan(UUID planId, WorkOrder order) {
        List<MaintenancePlanTaskTemplate> template = templates.findByPlan(planId);
        for (MaintenancePlanTaskTemplate t : template) addTask(order, new WorkOrderTaskInput(t.getSlotId(), t.getType(), t.getInstructions()), null);
        return template.size();
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, WorkOrderTaskSummary> summaries(Collection<UUID> workOrderIds) {
        if (workOrderIds.isEmpty()) return Map.of();
        return tasks.summarize(workOrderIds).stream().collect(Collectors.toMap(WorkOrderTaskRepository.Summary::getWorkOrderId,
                s -> new WorkOrderTaskSummary(s.getOpenCount(), s.getDoneCount(), s.getSkippedCount())));
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasTasks(UUID workOrderId) {
        return tasks.existsByWorkOrderId(workOrderId);
    }

    // ---- helpers ----

    /** Adds one task to a locked work order; {@code actor} null = the system. */
    private WorkOrderTask addTask(WorkOrder order, WorkOrderTaskInput input, User actor) {
        if (order.getStatus().finished()) throw conflict("INVALID_WORK_ORDER_TRANSITION", "cannot add a task to a " + order.getStatus() + " work order");
        slots.findByIdAndMachineId(input.slotId(), order.getMachineId())
                .orElseThrow(() -> new BadRequestException("slotId must be a slot of the work order's machine"));
        if (!assigneeCanOperate(order))
            throw new BadRequestException(ASSIGNEE_CANNOT_OPERATE + ": the assignee cannot operate machine columns (MAINTENANCE_COMMAND_EXECUTE); "
                    + "assign a user who holds it before adding tasks");
        if (tasks.existsByWorkOrderIdAndSlotIdAndType(order.getId(), input.slotId(), input.type()))
            throw conflict(TASK_DUPLICATE, "this work order already has a " + input.type() + " task on that slot");
        var task = new WorkOrderTask();
        task.setWorkOrderId(order.getId());
        task.setMachineId(order.getMachineId());
        task.setSlotId(input.slotId());
        task.setType(input.type());
        task.setInstructions(input.instructions());
        task.setCreatedBy(actor);
        tasks.saveAndFlush(task);
        // The read-only slot association of a new entity is only populated by a reload.
        entityManager.refresh(task);
        workOrderService.recordTaskEvent(order, WorkOrderEventType.TASK_ADDED, actor, null, details(task, slotCode(input.slotId())));
        return task;
    }

    private boolean assigneeCanOperate(WorkOrder order) {
        if (order.getAssignee() == null) return true;
        return !workOrders.findUsersHolding(List.of(order.getAssignee().getId()), Permissions.MAINTENANCE_COMMAND_EXECUTE).isEmpty();
    }

    private WorkOrderTask lockTask(WorkOrder order, UUID taskId) {
        return tasks.findForUpdateById(taskId).filter(t -> t.getWorkOrderId().equals(order.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Work order task not found"));
    }

    private static void requireOpen(WorkOrderTask task) {
        if (task.getStatus() != WorkOrderTaskStatus.OPEN) throw conflict(TASK_NOT_OPEN, "the task is " + task.getStatus() + "; reopen it first");
    }

    /** Marking a task is the assignee's statement about their work; a manager acting for them is not enough (unlike column operations, #104). */
    private static void requireAssignee(WorkOrder order, User actor) {
        if (!ColumnOperationGuard.isAssignee(order, actor.getId())) throw new ResourceNotFoundException("Work order not found");
    }

    private WorkOrderTaskResponse single(WorkOrder order, UUID taskId) {
        return view(order, tasks.findByWorkOrder(order.getId()).stream().filter(t -> t.getId().equals(taskId)).toList()).getFirst();
    }

    private List<WorkOrderTaskResponse> view(WorkOrder order, List<WorkOrderTask> list) {
        if (list.isEmpty()) return List.of();
        Instant now = now();
        Machine machine = machines.findById(order.getMachineId()).orElseThrow();
        String machineBlock = machineBlock(order, machine);
        boolean anyColumnOpen = !slots.findOpenColumnCodes(machine.getId()).isEmpty();
        Map<UUID, List<MaintenanceCommand>> byTask = commands.findByTaskIds(list.stream().map(WorkOrderTask::getId).toList()).stream()
                .collect(Collectors.groupingBy(MaintenanceCommand::getTaskId));
        Map<UUID, List<InventoryItem>> physicalBySlot = new HashMap<>();
        Map<UUID, WorkOrderTaskRepository.SlotCounts> countsBySlot = new HashMap<>();
        List<WorkOrderTaskResponse> out = new ArrayList<>();
        for (WorkOrderTask task : list) {
            MachineSlot slot = task.getSlot();
            List<InventoryItem> physical = physicalBySlot.computeIfAbsent(slot.getId(), this::physical);
            var counts = countsBySlot.computeIfAbsent(slot.getId(), id -> tasks.countSlot(id, now));
            InventoryItem head = physical.isEmpty() ? null : physical.getFirst();
            InventoryStatus headStatus = head == null ? null : TaskScope.isExpired(head, now) ? InventoryStatus.EXPIRED : head.getStatus();
            List<MaintenanceOperation> allowed = new ArrayList<>();
            String blocked = task.getStatus() != WorkOrderTaskStatus.OPEN ? "TASK_CLOSED" : machineBlock;
            if (blocked == null) blocked = allowed(task, slot, head, counts, anyColumnOpen, now, allowed);
            var commandViews = byTask.getOrDefault(task.getId(), List.of()).stream().map(c -> new WorkOrderTaskResponse.TaskCommand(c.getId(),
                    c.getCommandCode(), c.getOperation(), c.getStatus(), c.getRemovedCount(), c.getFinishedAt())).toList();
            out.add(new WorkOrderTaskResponse(task.getId(), task.getWorkOrderId(), slot.getId(), slot.getSlotCode(), task.getType(), task.getStatus(),
                    task.getInstructions(), task.getRemovedCount(), TaskConditions.remaining(task.getType(), counts), headStatus,
                    requiresEmptyColumn(task.getType(), physical, now), allowed.isEmpty() ? List.of() : List.copyOf(allowed), allowed.isEmpty() ? blocked : null,
                    commandViews, task.getSkipReason(), task.getDoneAt(), WorkOrderService.user(task.getDoneBy()), WorkOrderService.user(task.getCreatedBy()),
                    task.getVersion(), task.getCreatedAt()));
        }
        return out;
    }

    /** Machine-wide reasons nothing can be sent now (null: none). Same order as the command endpoint checks them. */
    private String machineBlock(WorkOrder order, Machine machine) {
        if (order.getStatus() != WorkOrderStatus.IN_PROGRESS) return "WORK_ORDER_NOT_IN_PROGRESS";
        if (machine.getStatus() != MachineStatus.MAINTENANCE) return "MACHINE_NOT_IN_MAINTENANCE";
        if (commands.existsByMachineIdAndStatusIn(machine.getId(), MaintenanceCommandStatus.UNFINISHED)
                || dispenseCommands.existsByMachineIdAndStatusIn(machine.getId(), DISPENSE_IN_FLIGHT)) return "MACHINE_COMMAND_IN_PROGRESS";
        if (connectivity.evaluate(machine) != MachineConnectivity.ONLINE) return "MACHINE_OFFLINE";
        return null;
    }

    /** Fills {@code allowed} with the operations the task allows on the slot now, or returns why none. */
    private static String allowed(WorkOrderTask task, MachineSlot slot, InventoryItem head, WorkOrderTaskRepository.SlotCounts counts,
            boolean anyColumnOpen, Instant now, List<MaintenanceOperation> allowed) {
        if (task.getType() == WorkOrderTaskType.EMPTY_COLUMN && slot.isColumnOpen()) {
            allowed.add(MaintenanceOperation.CLOSE_COLUMN);
            return null;
        }
        if (anyColumnOpen) return "COLUMN_OPEN";
        if (counts.getReserved() > 0) return "SLOT_HAS_RESERVED_ITEM";
        switch (task.getType()) {
            case GATE_SERVICE -> allowed.add(slot.isRefillGateOpen() ? MaintenanceOperation.CLOSE_REFILL : MaintenanceOperation.OPEN_REFILL);
            case EMPTY_COLUMN -> {
                if (slot.isRefillGateOpen()) return "REFILL_GATE_OPEN";
                if (counts.getPhysical() == 0) return "SLOT_EMPTY";
                allowed.add(MaintenanceOperation.EMPTY_COLUMN);
            }
            default -> {
                if (slot.isRefillGateOpen()) return "REFILL_GATE_OPEN";
                if (head == null) return "SLOT_EMPTY";
                if (!inScope(task.getType(), head, now)) return "HEAD_NOT_IN_SCOPE";
                allowed.add(MaintenanceOperation.REMOVE_ITEM);
            }
        }
        return null;
    }

    private static boolean inScope(WorkOrderTaskType type, InventoryItem item, Instant now) {
        return switch (type) {
            case REMOVE_EXPIRED -> TaskScope.isExpired(item, now);
            case REMOVE_JAMMED -> item.getStatus() == InventoryStatus.DISPENSE_FAILED;
            case REMOVE_DAMAGED, EMPTY_COLUMN -> REMOVABLE.contains(item.getStatus());
            case GATE_SERVICE -> false;
        };
    }

    /** REMOVE_EXPIRED / REMOVE_JAMMED: an in-scope bowl sits behind (above) a bowl out of scope, which REMOVE_ITEM cannot take. */
    static boolean requiresEmptyColumn(WorkOrderTaskType type, List<InventoryItem> physical, Instant now) {
        if (type != WorkOrderTaskType.REMOVE_EXPIRED && type != WorkOrderTaskType.REMOVE_JAMMED) return false;
        boolean blocked = false;
        for (InventoryItem item : physical) {
            boolean in = inScope(type, item, now);
            if (in && blocked) return true;
            if (!in) blocked = true;
        }
        return false;
    }

    private List<InventoryItem> physical(UUID slotId) {
        return items.findHeadCandidates(slotId, PHYSICAL, Pageable.unpaged());
    }

    private String slotCode(UUID slotId) {
        return slots.findById(slotId).map(MachineSlot::getSlotCode).orElse(null);
    }

    private static ObjectNode details(WorkOrderTask task) {
        return details(task, task.getSlot() == null ? null : task.getSlot().getSlotCode());
    }

    private static ObjectNode details(WorkOrderTask task, String slotCode) {
        return JsonNodeFactory.instance.objectNode().put("taskId", task.getId().toString()).put("type", task.getType().name())
                .put("slotId", task.getSlotId().toString()).put("slotCode", slotCode).put("removedCount", task.getRemovedCount());
    }

    private User actor() {
        var principal = (AuthenticatedUser) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        return users.findById(principal.getId()).orElseThrow(() -> new ResourceNotFoundException("Actor not found"));
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static ConflictException conflict(String code, String message) {
        return new ConflictException(code + ": " + message);
    }
}
