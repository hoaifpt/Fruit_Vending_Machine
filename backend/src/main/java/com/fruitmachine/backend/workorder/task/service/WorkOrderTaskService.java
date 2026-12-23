package com.fruitmachine.backend.workorder.task.service;

import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import org.springframework.data.domain.PageRequest;
import java.util.Comparator;
import com.fruitmachine.backend.machine.service.FirmwareVersion;
import com.fruitmachine.backend.maintenance.enums.MaintenanceReason;
import com.fruitmachine.backend.workorder.dto.CheckOutRequest;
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
 * Issue #93: tasks of a work order. Admin (WORK_ORDER_MANAGE) plans them while the work order is not finished;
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
    /** Issue #146: the column's restock line needs the space its EMPTY_COLUMN task frees. */
    public static final String LINE_EXCEEDS_FREE_SPACE = "LINE_EXCEEDS_FREE_SPACE";
    public static final String TASK_IN_USE = "TASK_IN_USE";
    public static final String TASK_NOT_OPEN = "TASK_NOT_OPEN";
    public static final String TASK_NOT_REOPENABLE = "TASK_NOT_REOPENABLE";
    public static final String TASK_CONDITION_NOT_MET = "TASK_CONDITION_NOT_MET";
    public static final String TASKS_INCOMPLETE = "TASKS_INCOMPLETE";
    public static final String ASSIGNEE_CANNOT_OPERATE = "ASSIGNEE_CANNOT_OPERATE";
    public static final String STALE_VERSION = "STALE_VERSION";
    public static final String TASK_TYPE_RETIRED = "TASK_TYPE_RETIRED";
    public static final String RESULT_REQUIRED = "RESULT_REQUIRED";
    public static final String RESULT_NOT_NEEDED = "RESULT_NOT_NEEDED";
    public static final String INSPECTION_NOT_NEEDED = "INSPECTION_NOT_NEEDED";
    public static final String COLUMN_OPEN = "COLUMN_OPEN";
    public static final String MACHINE_COMMAND_IN_PROGRESS = "MACHINE_COMMAND_IN_PROGRESS";
    /** Bowls a result may take out: never a reserved one, nor a jammed one (it belongs to an order and leaves through REMOVE_JAMMED). */
    static final Set<InventoryStatus> REMOVABLE_BY_RESULT = EnumSet.of(InventoryStatus.AVAILABLE, InventoryStatus.EXPIRED);
    /** Issue #158 (BE-3): what emptying a column (EMPTY_COLUMN, BATCH_BLOCKED) also takes: jammed bowls and reservations of finished orders. */
    static final Set<InventoryStatus> CLEARED_FIRST = EnumSet.of(InventoryStatus.DISPENSE_FAILED, InventoryStatus.RESERVED);
    static final String ORPHAN_RESERVATION = "ORPHAN_RESERVATION";
    static final Set<InventoryStatus> PHYSICAL = EnumSet.of(InventoryStatus.AVAILABLE, InventoryStatus.RESERVED, InventoryStatus.EXPIRED,
            InventoryStatus.DISPENSE_FAILED);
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
    private final com.fruitmachine.backend.machine.repository.MachineCommandLockRepository machineLock;
    private final com.fruitmachine.backend.inventory.repository.InventoryTransactionRepository history;
    private final TaskProgress taskProgress;
    private final jakarta.persistence.EntityManager entityManager;
    private final com.fruitmachine.backend.order.repository.OrderItemAllocationRepository allocations;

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
        return new WorkOrderTaskAddedResponse(view);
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
        requireNotNeededByLines(order, task);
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
        // Issue #125: the bowls of a result task are counted through its result; the others are done with every gate closed.
        if (task.getType().needsResult())
            throw conflict(RESULT_REQUIRED, "enter the bowls taken out with POST /work-orders/" + order.getId() + "/tasks/" + task.getId() + "/result");
        if (slot.anyGateOpen()) throw conflict(TASK_CONDITION_NOT_MET, "close the gates of column " + slot.describeGates() + " first");
        if (task.getType() == WorkOrderTaskType.REMOVE_JAMMED) {
            var counts = tasks.countSlot(slot.getId(), now);
            if (!TaskConditions.met(task, counts, slot, false))
                throw conflict(TASK_CONDITION_NOT_MET, counts.getJammed() > 0 ? counts.getJammed() + " jammed bowl(s) remain in column " + slot.getSlotCode()
                        + "; skip the task with a reason if they stay" : "no bowl in the selling position of column " + slot.getSlotCode() + ": drop one bowl (FEED_ONE)");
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
        requireNotNeededByLines(order, task);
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
        if (task.getType().retired()) throw conflict(TASK_TYPE_RETIRED, "a " + task.getType() + " task cannot be reopened; add a task of its job instead");
        // Issue #125: a result took the bowls out already.
        boolean manuallyDone = task.getStatus() == WorkOrderTaskStatus.DONE && task.getDoneBy() != null && task.getReportedCount() == null;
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

    /** Check-out (issue #109): every task DONE or SKIPPED. */
    @Override
    public void check(WorkOrder order, CheckOutRequest request) {
        Instant now = now();
        List<String> open = new ArrayList<>();
        List<Map<String, Object>> details = new ArrayList<>();
        for (WorkOrderTask task : tasks.findByWorkOrder(order.getId())) {
            if (task.getStatus() != WorkOrderTaskStatus.OPEN) continue;
            Long remaining = TaskConditions.remaining(task, tasks.countSlot(task.getSlotId(), now));
            open.add(task.getSlot().getSlotCode() + " " + task.getType() + (remaining == null ? "" : " (" + remaining + " remaining)"));
            // Issue #170: the tasks left as data.
            Map<String, Object> left = new java.util.LinkedHashMap<>();
            left.put("taskId", task.getId());
            left.put("slotCode", task.getSlot().getSlotCode());
            left.put("type", task.getType().name());
            left.put("remaining", remaining);
            details.add(left);
        }
        if (!open.isEmpty())
            throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.TASKS_INCOMPLETE, Map.of("tasks", details),
                    TASKS_INCOMPLETE + ": finish or skip (with a reason) every task first: " + String.join(", ", open));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void alertDefaults(WorkOrder order, Alert alert, User actor, boolean strict) {
        if (alert.getSlotId() == null) return;
        WorkOrderTaskType type = alert.getType() == AlertType.PRODUCT_EXPIRED ? WorkOrderTaskType.REMOVE_EXPIRED
                : alert.getType() == AlertType.DISPENSE_FAILED ? WorkOrderTaskType.REMOVE_JAMMED : null;
        if (type == null) return;
        if (!fits(order, type, slotCode(alert.getSlotId()))) return;
        if (!strict && !assigneeCanOperate(order)) {
            log.warn("Work order {}: default tasks for alert {} left out, the assignee cannot operate the machine", order.getCode(), alert.getId());
            return;
        }
        if (!tasks.existsByWorkOrderIdAndSlotIdAndType(order.getId(), alert.getSlotId(), type))
            addTask(order, new WorkOrderTaskInput(alert.getSlotId(), type, null, null), actor);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void recallBatch(WorkOrder order, Collection<UUID> slotIds, String instructions) {
        for (UUID slotId : slotIds)
            if (fits(order, WorkOrderTaskType.REMOVE_DAMAGED, slotCode(slotId)))
                addTask(order, new WorkOrderTaskInput(slotId, WorkOrderTaskType.REMOVE_DAMAGED, MaintenanceReason.BATCH_BLOCKED, instructions), null);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void addTaskByCaller(WorkOrder order, UUID slotId, WorkOrderTaskType type) {
        if (tasks.existsByWorkOrderIdAndSlotIdAndType(order.getId(), slotId, type)) return;
        User actor = actor();
        addTask(order, new WorkOrderTaskInput(slotId, type, null, null), actor);
        if (order.getStatus() == WorkOrderStatus.IN_PROGRESS)
            events.publishEvent(new WorkOrderNotice(order.getId(), WorkOrderNotice.Kind.TASK_ADDED, actor.getId()));
    }

    @Override
    @Transactional(readOnly = true)
    public boolean emptiesSlot(UUID workOrderId, UUID slotId) {
        return tasks.existsByWorkOrderIdAndSlotIdAndTypeAndStatusIn(workOrderId, slotId, WorkOrderTaskType.EMPTY_COLUMN,
                EnumSet.of(WorkOrderTaskStatus.OPEN, WorkOrderTaskStatus.DONE));
    }

    /**
     * Issue #146: an EMPTY_COLUMN task that a restock line relies on (its remaining bowls do not fit next to the bowls in the column now) cannot be
     * skipped or deleted while no other OPEN or DONE EMPTY_COLUMN task covers the column.
     */
    private void requireNotNeededByLines(WorkOrder order, WorkOrderTask task) {
        if (task.getType() != WorkOrderTaskType.EMPTY_COLUMN || order.getType() != com.fruitmachine.backend.workorder.enums.WorkOrderType.RESTOCK) return;
        boolean other = tasks.findByWorkOrder(order.getId()).stream().anyMatch(t -> !t.getId().equals(task.getId()) && t.getSlotId().equals(task.getSlotId())
                && t.getType() == WorkOrderTaskType.EMPTY_COLUMN && (t.getStatus() == WorkOrderTaskStatus.OPEN || t.getStatus() == WorkOrderTaskStatus.DONE));
        if (other) return;
        Integer needed = tasks.maxRemainingPlanned(order.getId(), task.getSlotId());
        if (needed == null) return;
        MachineSlot slot = slots.findById(task.getSlotId()).orElseThrow();
        long free = Math.max(0, slot.getCapacity() - items.countBySlotIdAndStatusIn(slot.getId(), PHYSICAL));
        if (needed > free)
            throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.LINE_EXCEEDS_FREE_SPACE, Map.of("slotCode", slot.getSlotCode(), "free", free),
                    LINE_EXCEEDS_FREE_SPACE + ": giảm số nạp của ngăn " + slot.getSlotCode() + " xuống " + free + " trước khi bỏ việc xả cột"
                    + " (Staff: báo Admin sửa phiếu nạp hàng)");
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean addSystemTask(WorkOrder order, UUID slotId, WorkOrderTaskType type, String instructions, boolean strict) {
        if (tasks.existsByWorkOrderIdAndSlotIdAndType(order.getId(), slotId, type)) return false;
        if (!fits(order, type, slotCode(slotId))) return false;
        if (!strict && !assigneeCanOperate(order)) {
            log.warn("Work order {}: {} task left out, the assignee cannot operate the machine", order.getCode(), type);
            return false;
        }
        addTask(order, new WorkOrderTaskInput(slotId, type, null, instructions), null);
        if (order.getStatus() == WorkOrderStatus.IN_PROGRESS) events.publishEvent(new WorkOrderNotice(order.getId(), WorkOrderNotice.Kind.TASK_ADDED, null));
        return true;
    }

    /** Issue #93: the plan's task templates, copied into a work order it generated (system, like the checklist). */
    @Transactional(propagation = Propagation.MANDATORY)
    public int copyFromPlan(UUID planId, WorkOrder order) {
        List<MaintenancePlanTaskTemplate> template = templates.findByPlan(planId);
        int copied = 0;
        for (MaintenancePlanTaskTemplate t : template) {
            // Issue #168: an older template of a type the work order no longer takes is left out (note + WARN).
            if (!t.getType().retired() && !fits(order, t.getType(), slotCode(t.getSlotId()))) continue;
            addTask(order, new WorkOrderTaskInput(t.getSlotId(), t.getType(), t.getReasonHint(), t.getInstructions()), null);
            copied++;
        }
        return copied;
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
        requireUsable(input);
        TaskTypes.require(order.getType(), input.type(), "type");
        if (tasks.existsByWorkOrderIdAndSlotIdAndType(order.getId(), input.slotId(), input.type()))
            throw conflict(TASK_DUPLICATE, "this work order already has a " + input.type() + " task on that slot");
        var task = new WorkOrderTask();
        task.setWorkOrderId(order.getId());
        task.setMachineId(order.getMachineId());
        task.setSlotId(input.slotId());
        task.setType(input.type());
        task.setReasonHint(input.reasonHint());
        task.setInstructions(input.instructions());
        task.setCreatedBy(actor);
        tasks.saveAndFlush(task);
        // The read-only slot association of a new entity is only populated by a reload.
        entityManager.refresh(task);
        workOrderService.recordTaskEvent(order, WorkOrderEventType.TASK_ADDED, actor, null, details(task, slotCode(input.slotId())));
        return task;
    }

    /**
     * Issue #168 (FLOW-4e): whether a task the system wants to add fits the work order's type; if not, it is left out with a system note on the
     * work order and a WARN.
     */
    private boolean fits(WorkOrder order, WorkOrderTaskType type, String slotCode) {
        if (TaskTypes.allowed(order.getType(), type)) return true;
        log.warn("Work order {}: {} task on column {} left out, a {} work order does not take it", order.getCode(), type, slotCode, order.getType());
        workOrderService.recordSystemNote(order, "Không thêm việc " + type + " ở ngăn " + slotCode + ": phiếu " + order.getType() + " không nhận loại việc này",
                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("taskType", type.name()).put("slotCode", slotCode)
                        .put("reason", "TASK_TYPE_NOT_ALLOWED"));
        return false;
    }

    /** Also for the templates of a plan. */
    public static void requireUsable(WorkOrderTaskInput input) {
        if (input.type().retired())
            throw new BadRequestException(TASK_TYPE_RETIRED + ": " + input.type() + " is no longer used; send REFILL, REMOVE_EXPIRED, REMOVE_DAMAGED, EMPTY_COLUMN, "
                    + "REMOVE_JAMMED or GATE_SERVICE");
        if (input.reasonHint() != null && (input.type() != WorkOrderTaskType.REMOVE_DAMAGED || input.reasonHint() != MaintenanceReason.BATCH_BLOCKED))
            throw new BadRequestException("reasonHint is only BATCH_BLOCKED, with REMOVE_DAMAGED");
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
        com.fruitmachine.backend.workorder.service.WorkOrderAccess.requireAssignee(order, actor.getId());
    }

    private WorkOrderTaskResponse single(WorkOrder order, UUID taskId) {
        return view(order, tasks.findByWorkOrder(order.getId()).stream().filter(t -> t.getId().equals(taskId)).toList()).getFirst();
    }

    private List<WorkOrderTaskResponse> view(WorkOrder order, List<WorkOrderTask> list) {
        if (list.isEmpty()) return List.of();
        Instant now = now();
        Machine machine = machines.findById(order.getMachineId()).orElseThrow();
        String machineBlock = machineBlock(order, machine);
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
            InventoryStatus headStatus = head == null ? null : head.getStatus() == InventoryStatus.AVAILABLE && !head.getBatch().getExpiresAt().isAfter(now)
                    ? InventoryStatus.EXPIRED : head.getStatus();
            List<MaintenanceOperation> allowed = new ArrayList<>();
            String blocked = task.getStatus() != WorkOrderTaskStatus.OPEN ? "TASK_CLOSED" : machineBlock;
            if (blocked == null) blocked = allowed(task, slot, counts, machine.getFirmwareVersion(), allowed);
            var commandViews = byTask.getOrDefault(task.getId(), List.of()).stream().map(c -> new WorkOrderTaskResponse.TaskCommand(c.getId(),
                    c.getCommandCode(), c.getOperation(), c.getStatus(), c.getRemovedCount(), c.getFinishedAt())).toList();
            Integer expected = task.getStatus() != WorkOrderTaskStatus.OPEN ? task.getExpectedCount()
                    : expected(task, physical, now);
            // Issue #158: emptying also takes the jammed bowls and the reservations of finished orders.
            if (expected != null && task.getStatus() == WorkOrderTaskStatus.OPEN && task.getType() == WorkOrderTaskType.EMPTY_COLUMN)
                expected += clearedFirst(slot.getId(), now).size();
            out.add(new WorkOrderTaskResponse(task.getId(), task.getWorkOrderId(), slot.getId(), slot.getSlotCode(), task.getType(), task.getReasonHint(), task.getStatus(),
                    task.getInstructions(), task.getRemovedCount(), TaskConditions.remaining(task, counts), headStatus,
                    slot.isLowerOpen(), slot.isUpperOpen(), slot.isHeadReady(), task.getType().needsResult(), expected, task.getReportedCount(), task.getResultNote(),
                    task.getInspectedCount(), task.getInspectionNote(), task.isCountMismatch(),
                    allowed.isEmpty() ? List.of() : List.copyOf(allowed),
                    allowed.isEmpty() ? blocked : null,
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

    /** Fills {@code allowed} with the controls of the task that make sense for the gates as they are, or returns why none. */
    /**
     * Issue #168 (GATE-6, SENSOR-1): the six controls, whatever the task type: opens for the gates that are closed, closes for those open; other
     * columns' gates do not matter. FEED_ONE is still accepted by the endpoint but no longer offered.
     */
    private static String allowed(WorkOrderTask task, MachineSlot slot, WorkOrderTaskRepository.SlotCounts counts, String firmware,
            List<MaintenanceOperation> allowed) {
        boolean old = false;
        if (task.getType().retired()) return "TASK_CLOSED";
        for (MaintenanceOperation operation : List.of(MaintenanceOperation.OPEN_LOWER, MaintenanceOperation.CLOSE_LOWER, MaintenanceOperation.OPEN_UPPER,
                MaintenanceOperation.CLOSE_UPPER, MaintenanceOperation.OPEN_ALL, MaintenanceOperation.CLOSE_ALL)) {
            boolean fits = operation.closes() ? (!operation.lower() || slot.isLowerOpen()) && (!operation.upper() || slot.isUpperOpen())
                    : !(operation.lower() && slot.isLowerOpen()) && !(operation.upper() && slot.isUpperOpen());
            if (!fits || (!operation.closes() && counts.getReserved() > 0)) continue;
            if (operation.needsColumnControls() && !FirmwareVersion.hasColumnControls(firmware)) old = true;
            else allowed.add(operation);
        }
        if (!allowed.isEmpty()) return null;
        return old ? "FIRMWARE_UNSUPPORTED" : "SLOT_HAS_RESERVED_ITEM";
    }

    /**
     * Issue #125: what the result of an OPEN task is compared with; null when there is nothing to compare. Issue #168 (SENSOR-1): from stock
     * only, never from the drop switch; damaged bowls are counted by the person (null: no comparison, note optional).
     */
    public static Integer expected(WorkOrderTask task, List<InventoryItem> physical, Instant now) {
        if (!task.getType().needsResult()) return null;
        if (task.damagedBowls()) return null;
        return (int) physical.stream().filter(i -> REMOVABLE_BY_RESULT.contains(i.getStatus()) && TaskScope.covers(task, i, now)).count();
    }

    // ---- issue #125: inspection and result ----

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    public WorkOrderTaskResponse inspect(UUID workOrderId, UUID taskId, @Valid com.fruitmachine.backend.workorder.task.dto.TaskInspectionRequest request) {
        User actor = actor();
        WorkOrder order = workOrderService.lockInProgress(workOrderId);
        WorkOrderTask task = lockTask(order, taskId);
        requireOpen(task);
        if (task.getType() != WorkOrderTaskType.REMOVE_DAMAGED || task.getReasonHint() == MaintenanceReason.BATCH_BLOCKED)
            throw conflict(INSPECTION_NOT_NEEDED, "only a REMOVE_DAMAGED task of damaged bowls is inspected (task is " + task.getType()
                    + (task.getReasonHint() == null ? "" : " " + task.getReasonHint()) + ")");
        long bowls = items.countBySlotIdAndStatusIn(task.getSlotId(), PHYSICAL);
        if (request.count() > bowls)
            throw new BadRequestException("count is more than the column holds", Map.of("count", "at most " + bowls));
        task.setInspectedCount(request.count());
        task.setInspectionNote(request.note());
        task.setInspectedAt(now());
        task.setInspectedBy(actor);
        tasks.flush();
        workOrderService.recordTaskEvent(order, WorkOrderEventType.TASK_INSPECTED, actor, request.note(), details(task).put("count", request.count()));
        return single(order, task.getId());
    }

    /**
     * Issue #125: the bowls taken out for a task, entered once with every gate of the column closed. Lock order: machine command lock, work
     * order, slot, bowls (id order), task. The bowls go head first (the task's own bowls first); the task is DONE.
     */
    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    public WorkOrderTaskResponse result(UUID workOrderId, UUID taskId, @Valid com.fruitmachine.backend.workorder.task.dto.TaskResultRequest request) {
        User actor = actor();
        UUID machineId = workOrders.findMachineIdById(workOrderId).orElseThrow(() -> new ResourceNotFoundException("Work order not found"));
        machineLock.acquire(machineId);
        WorkOrder order = workOrderService.lockInProgress(workOrderId);
        WorkOrderTask peek = tasks.findById(taskId).filter(t -> t.getWorkOrderId().equals(order.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Work order task not found"));
        MachineSlot slot = slots.findForUpdateById(peek.getSlotId()).orElseThrow();
        boolean clears = clearsColumn(peek);
        items.findForUpdateBySlotIdAndStatusInOrderById(slot.getId(), clears ? WorkOrderTaskService.physicalOf(true) : REMOVABLE_BY_RESULT);
        WorkOrderTask task = lockTask(order, taskId);
        requireOpen(task);
        if (!task.getType().needsResult())
            throw conflict(RESULT_NOT_NEEDED, "only REMOVE_EXPIRED, REMOVE_DAMAGED and EMPTY_COLUMN take a result (task is " + task.getType() + ")");
        if (slot.anyGateOpen())
            throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.COLUMN_OPEN, Map.of("slotCode", slot.getSlotCode(), "gates", slot.describeGates()),
                    COLUMN_OPEN + ": close the gates of column " + slot.describeGates() + " first");
        if (commands.existsByMachineIdAndStatusIn(machineId, MaintenanceCommandStatus.UNFINISHED))
            throw conflict(MACHINE_COMMAND_IN_PROGRESS, "a maintenance command of this machine is not finished");
        Instant now = now();
        List<InventoryItem> removable = new ArrayList<>(items.findHeadCandidates(slot.getId(), REMOVABLE_BY_RESULT, Pageable.unpaged()));
        // Issue #158 (BE-3): emptying takes every bowl physically there that belongs to no live order, those first.
        List<InventoryItem> first = clears ? clearedFirst(slot.getId(), now) : List.of();
        if (request.count() > removable.size() + first.size())
            throw new BadRequestException("count is more than the bowls that can be taken out", Map.of("count", "at most " + (removable.size() + first.size())));
        List<InventoryItem> all = items.findHeadCandidates(slot.getId(), PHYSICAL, Pageable.unpaged());
        Integer expected = expected(task, all, now);
        if (expected != null && task.getType() == WorkOrderTaskType.EMPTY_COLUMN) expected += first.size();
        if (expected != null && request.count() != expected && request.note() == null)
            throw BadRequestException.field("note", com.fruitmachine.backend.common.error.ErrorCode.REQUIRED, Map.of("expected", expected),
                    "the count differs from the " + expected + " expected: say why");
        // The task's own bowls first (expired, of the blocked batch), then from the head: a stable sort keeps the column order.
        removable.sort(Comparator.comparingInt(i -> TaskScope.covers(task, i, now) ? 0 : 1));
        removable.addAll(0, first);
        MaintenanceReason reason = TaskScope.defaultReason(order, task);
        String why = reason.name() + (request.note() == null ? "" : ": " + request.note());
        for (InventoryItem bowl : removable.subList(0, request.count())) {
            String text = bowl.getStatus() == InventoryStatus.DISPENSE_FAILED ? MaintenanceReason.DISPENSE_FAILED.name()
                    : bowl.getStatus() == InventoryStatus.RESERVED ? ORPHAN_RESERVATION : why;
            if (bowl.getStatus() == InventoryStatus.RESERVED) {
                log.warn("Work order {}: reserved bowl {} of a finished order removed with column {}", order.getCode(), bowl.getId(), slot.getSlotCode());
            }
            remove(bowl, slot, task, actor, text.length() > 500 ? text.substring(0, 500) : text, now);
        }
        items.flush();
        history.flush();

        task.setStatus(WorkOrderTaskStatus.DONE);
        task.setDoneAt(now);
        task.setDoneBy(actor);
        // Issue #168: damaged bowls have nothing to compare; the stored expected count is the person's own (ck_work_order_tasks_result).
        task.setExpectedCount(expected != null ? expected : request.count());
        task.setReportedCount(request.count());
        task.setResultNote(request.note());
        task.setRemovedCount(task.getRemovedCount() + request.count());
        // Issue #168 (SENSOR-1): the drop switch is not compared any more.
        task.setCountMismatch(false);
        tasks.flush();
        // Issue #168 (FLOW-4a): bowls left after the last close was CLOSE_LOWER (the upper gate stayed closed): the selling position is empty.
        // A CLOSE_ALL or CLOSE_UPPER let the stack come down onto the lower gate.
        if (request.count() > 0 && items.countBySlotIdAndStatusIn(slot.getId(), PHYSICAL) > 0
                && commands.lastBookedClose(slot.getId(), order.getId(), PageRequest.of(0, 1)).stream().findFirst()
                        .map(op -> op == MaintenanceOperation.CLOSE_LOWER).orElse(false)) {
            if (slot.isHeadReady()) events.publishEvent(DataChangedEvent.of(RealtimeTopic.MACHINE, machineId, machineId));
            slot.setHeadReady(false);
            slots.flush();
        }
        if (request.count() > 0) events.publishEvent(DataChangedEvent.of(RealtimeTopic.INVENTORY, slot.getId(), machineId));
        workOrderService.recordTaskEvent(order, WorkOrderEventType.TASK_RESULT, actor, request.note(), details(task).put("expected", expected)
                .put("reported", request.count()).put("countMismatch", false));
        taskProgress.slotChanged(slot.getId(), now);
        return single(order, task.getId());
    }

    private void remove(InventoryItem bowl, MachineSlot slot, WorkOrderTask task, User actor, String reason, Instant now) {
        InventoryStatus before = bowl.getStatus();
        bowl.setStatus(InventoryStatus.REMOVED);
        bowl.setRemovedAt(bowl.getLoadedAt() != null && now.isBefore(bowl.getLoadedAt()) ? bowl.getLoadedAt() : now);
        var event = new com.fruitmachine.backend.inventory.entity.InventoryTransaction();
        event.setInventoryItem(bowl);
        event.setMachineId(slot.getMachineId() != null ? slot.getMachineId() : task.getMachineId());
        event.setSlotId(slot.getId());
        event.setType(com.fruitmachine.backend.inventory.enums.InventoryTransactionType.REMOVE);
        event.setReferenceId(task.getId());
        event.setPerformedBy(actor);
        event.setReason(reason);
        event.setStatusBefore(before);
        event.setStatusAfter(InventoryStatus.REMOVED);
        history.save(event);
        // Issue #197: the order that was given this bowl (jammed, or reserved by a finished order) no longer holds it.
        allocations.removeLiveOf(bowl.getId(), bowl.getRemovedAt());
    }

    /** Issue #158: an EMPTY_COLUMN task, or the removal of a blocked batch: the column is cleared. */
    static boolean clearsColumn(WorkOrderTask task) {
        return task.getType() == WorkOrderTaskType.EMPTY_COLUMN
                || (task.getType() == WorkOrderTaskType.REMOVE_DAMAGED && task.getReasonHint() == MaintenanceReason.BATCH_BLOCKED);
    }

    private static Set<InventoryStatus> physicalOf(boolean clears) {
        Set<InventoryStatus> out = EnumSet.copyOf(REMOVABLE_BY_RESULT);
        if (clears) out.addAll(CLEARED_FIRST);
        return out;
    }

    /** Issue #158: the DISPENSE_FAILED bowls and the RESERVED bowls of finished orders in the column, in column order. */
    private List<InventoryItem> clearedFirst(UUID slotId, Instant now) {
        Set<UUID> orphans = Set.copyOf(items.findOrphanReservedIds(slotId, now));
        return items.findHeadCandidates(slotId, CLEARED_FIRST, Pageable.unpaged()).stream()
                .filter(i -> i.getStatus() == InventoryStatus.DISPENSE_FAILED || orphans.contains(i.getId())).toList();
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
                .put("reasonHint", task.getReasonHint() == null ? null : task.getReasonHint().name())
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
