package com.fruitmachine.backend.workorder.task.service;

import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.inventory.entity.InventoryItem;
import com.fruitmachine.backend.inventory.enums.InventoryStatus;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.maintenance.entity.MaintenanceCommand;
import com.fruitmachine.backend.maintenance.enums.MaintenanceOperation;
import com.fruitmachine.backend.maintenance.enums.MaintenanceReason;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.enums.WorkOrderType;
import com.fruitmachine.backend.workorder.task.entity.WorkOrderTask;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskStatus;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType;
import com.fruitmachine.backend.workorder.task.repository.WorkOrderTaskRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issue #93: which task of the work order allows a column operation on a slot, and the reason it records. Called after the
 * ColumnOperationGuard (assignee or manager, IN_PROGRESS work order of the machine) and the command's own preconditions, under their locks.
 * A work order with {@code legacy_column_scope} keeps the V30 rule (no task, reason chosen by the caller): the caller does not ask.
 */
@Component
@RequiredArgsConstructor
public class TaskScope {
    public static final String OPERATION_NOT_IN_TASKS = "OPERATION_NOT_IN_TASKS";
    public static final String REASON_MISMATCH = "REASON_MISMATCH";
    public static final String NOTE_REQUIRED = "NOTE_REQUIRED";
    /** Preference when several tasks of the slot fit and no taskId was sent. */
    private static final List<WorkOrderTaskType> PREFERENCE = List.of(WorkOrderTaskType.REMOVE_EXPIRED, WorkOrderTaskType.REMOVE_JAMMED,
            WorkOrderTaskType.EMPTY_COLUMN, WorkOrderTaskType.REMOVE_DAMAGED, WorkOrderTaskType.GATE_SERVICE);

    /** The task the operation is done for (null: allowed without a task) and the reason to record (null: none / inherited). */
    public record Decision(WorkOrderTask task, MaintenanceReason reason) { }

    private final WorkOrderTaskRepository tasks;
    private final Clock clock;

    /**
     * A maintenance command. {@code head} is the head bowl of the slot (REMOVE_ITEM), {@code parent} the EMPTY_COLUMN a CLOSE_COLUMN
     * finishes. Safety operations (CLOSE_COLUMN, CLOSE_REFILL) are always allowed; OPEN_REFILL is also allowed by a RESTOCK line.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Decision forCommand(WorkOrder order, MachineSlot slot, MaintenanceOperation operation, InventoryItem head, MaintenanceCommand parent,
            UUID taskId, MaintenanceReason requested, String note) {
        List<WorkOrderTask> ofSlot = tasks.findForUpdateByWorkOrderAndSlot(order.getId(), slot.getId());
        switch (operation) {
            case CLOSE_COLUMN -> {
                WorkOrderTask task = parent == null || parent.getTaskId() == null ? null
                        : ofSlot.stream().filter(t -> t.getId().equals(parent.getTaskId())).findFirst().orElse(null);
                return new Decision(task, null);
            }
            case CLOSE_REFILL -> {
                return new Decision(pick(fitting(ofSlot, WorkOrderTaskType.GATE_SERVICE), taskId, true), null);
            }
            case OPEN_REFILL -> {
                WorkOrderTask task = pick(fitting(ofSlot, WorkOrderTaskType.GATE_SERVICE), taskId, true);
                if (task == null && !(order.getType() == WorkOrderType.RESTOCK && tasks.hasRestockLine(order.getId(), slot.getId())))
                    throw notInTasks(operation, slot, ofSlot);
                return new Decision(task, null);
            }
            case EMPTY_COLUMN -> {
                WorkOrderTask task = pick(fitting(ofSlot, WorkOrderTaskType.EMPTY_COLUMN), taskId, false);
                if (task == null) throw notInTasks(operation, slot, ofSlot);
                return decide(order, task, requested, note);
            }
            case REMOVE_ITEM -> {
                List<WorkOrderTaskType> types = new ArrayList<>();
                if (head != null && isExpired(head, now())) types.add(WorkOrderTaskType.REMOVE_EXPIRED);
                if (head != null && head.getStatus() == InventoryStatus.DISPENSE_FAILED) types.add(WorkOrderTaskType.REMOVE_JAMMED);
                if (head != null) types.add(WorkOrderTaskType.REMOVE_DAMAGED);
                WorkOrderTask task = pick(fitting(ofSlot, types.toArray(WorkOrderTaskType[]::new)), taskId, false);
                if (task == null) throw notInTasks(operation, slot, ofSlot);
                return decide(order, task, requested, note);
            }
            default -> throw new IllegalArgumentException("No task scope for " + operation);
        }
    }

    /** A bowl taken out by hand: REMOVE_EXPIRED (expired bowl), REMOVE_JAMMED (DISPENSE_FAILED), EMPTY_COLUMN and REMOVE_DAMAGED (any). */
    @Transactional(propagation = Propagation.MANDATORY)
    public Decision forManualRemoval(WorkOrder order, MachineSlot slot, InventoryItem item, UUID taskId, String requestedReason, String note) {
        List<WorkOrderTask> ofSlot = tasks.findForUpdateByWorkOrderAndSlot(order.getId(), slot.getId());
        List<WorkOrderTaskType> types = new ArrayList<>();
        if (isExpired(item, now())) types.add(WorkOrderTaskType.REMOVE_EXPIRED);
        if (item.getStatus() == InventoryStatus.DISPENSE_FAILED) types.add(WorkOrderTaskType.REMOVE_JAMMED);
        types.add(WorkOrderTaskType.EMPTY_COLUMN);
        types.add(WorkOrderTaskType.REMOVE_DAMAGED);
        WorkOrderTask task = pick(fitting(ofSlot, types.toArray(WorkOrderTaskType[]::new)), taskId, false);
        if (task == null)
            throw new ConflictException(OPERATION_NOT_IN_TASKS + ": removing this " + item.getStatus() + " bowl of column " + slot.getSlotCode()
                    + " is not part of a task of this work order (" + describe(ofSlot) + ")");
        MaintenanceReason derived = task.getType().reason(order.getType() == WorkOrderType.RESTOCK);
        if (requestedReason != null && !requestedReason.equals(derived.name()))
            throw new BadRequestException(REASON_MISMATCH + ": the task " + task.getType() + " records reason " + derived + ", not " + requestedReason);
        if (task.getType() == WorkOrderTaskType.REMOVE_DAMAGED && note == null)
            throw new BadRequestException(NOTE_REQUIRED + ": describe the damage (note) for a REMOVE_DAMAGED task");
        return new Decision(task, derived);
    }

    /** Expired for task purposes: status EXPIRED, or AVAILABLE past the batch expiry (not yet marked). */
    public static boolean isExpired(InventoryItem item, Instant now) {
        return item.getStatus() == InventoryStatus.EXPIRED
                || (item.getStatus() == InventoryStatus.AVAILABLE && item.getBatch() != null && !item.getBatch().getExpiresAt().isAfter(now));
    }

    private Decision decide(WorkOrder order, WorkOrderTask task, MaintenanceReason requested, String note) {
        MaintenanceReason derived = task.getType().reason(order.getType() == WorkOrderType.RESTOCK);
        if (requested != null && requested != derived)
            throw new BadRequestException(REASON_MISMATCH + ": the task " + task.getType() + " records reason " + derived + ", not " + requested);
        if (task.getType() == WorkOrderTaskType.REMOVE_DAMAGED && note == null)
            throw new BadRequestException(NOTE_REQUIRED + ": describe the damage (note) for a REMOVE_DAMAGED task");
        return new Decision(task, derived);
    }

    private static List<WorkOrderTask> fitting(List<WorkOrderTask> ofSlot, WorkOrderTaskType... types) {
        List<WorkOrderTaskType> allowed = List.of(types);
        return ofSlot.stream().filter(t -> t.getStatus() == WorkOrderTaskStatus.OPEN && allowed.contains(t.getType()))
                .sorted(Comparator.comparingInt(t -> PREFERENCE.indexOf(t.getType()))).toList();
    }

    /** The task named by taskId (it must fit; otherwise none), or the preferred one. {@code optional}: a missing fit is not an error. */
    private static WorkOrderTask pick(List<WorkOrderTask> fitting, UUID taskId, boolean optional) {
        if (taskId == null) return fitting.isEmpty() ? null : fitting.getFirst();
        WorkOrderTask named = fitting.stream().filter(t -> t.getId().equals(taskId)).findFirst().orElse(null);
        if (named == null && optional && fitting.isEmpty()) return null;
        if (named == null) throw new ConflictException(OPERATION_NOT_IN_TASKS + ": task " + taskId + " does not allow this operation now");
        return named;
    }

    private static ConflictException notInTasks(MaintenanceOperation operation, MachineSlot slot, List<WorkOrderTask> ofSlot) {
        return new ConflictException(OPERATION_NOT_IN_TASKS + ": " + operation + " on column " + slot.getSlotCode()
                + " is not part of an open task of this work order (" + describe(ofSlot) + ")");
    }

    private static String describe(List<WorkOrderTask> ofSlot) {
        if (ofSlot.isEmpty()) return "no task on this column";
        return "tasks: " + ofSlot.stream().map(t -> t.getType() + " " + t.getStatus()).collect(Collectors.joining(", "));
    }

    private Instant now() {
        return clock.instant();
    }
}
