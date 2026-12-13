package com.fruitmachine.backend.workorder.task.service;

import java.time.Instant;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.inventory.entity.InventoryItem;
import com.fruitmachine.backend.inventory.enums.InventoryStatus;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.maintenance.enums.MaintenanceOperation;
import com.fruitmachine.backend.maintenance.enums.MaintenanceReason;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.enums.WorkOrderType;
import com.fruitmachine.backend.workorder.task.entity.WorkOrderTask;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskStatus;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType;
import com.fruitmachine.backend.workorder.task.repository.WorkOrderTaskRepository;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issues #93, #118: which task of the work order allows a column control on a slot. Called after the ColumnOperationGuard (assignee or
 * manager, IN_PROGRESS work order of the machine), under the caller's locks. A work order with {@code legacy_column_scope} has no tasks and
 * may do everything: the caller does not ask.
 */
@Component
@RequiredArgsConstructor
public class TaskScope {
    public static final String OPERATION_NOT_IN_TASKS = "OPERATION_NOT_IN_TASKS";
    /** Preference when several tasks of the slot fit and no taskId was sent. */
    private static final List<WorkOrderTaskType> PREFERENCE = List.of(WorkOrderTaskType.CLEAR_JAM, WorkOrderTaskType.REMOVE, WorkOrderTaskType.REFILL);

    private final WorkOrderTaskRepository tasks;

    /**
     * @param openedFor the task of the command that opened the gate a close finishes; null without one
     * @return the task the control is used for; null when it is allowed without one: a close (safe at any time), FEED_ONE into an empty
     *         selling position, and the upper gate or FEED_ONE on the slot of a restock line
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public WorkOrderTask forCommand(WorkOrder order, MachineSlot slot, MaintenanceOperation operation, UUID openedFor, UUID taskId) {
        List<WorkOrderTask> ofSlot = tasks.findForUpdateByWorkOrderAndSlot(order.getId(), slot.getId());
        List<WorkOrderTask> fitting = ofSlot.stream().filter(t -> t.getStatus() == WorkOrderTaskStatus.OPEN && t.getType().allows(operation)).toList();
        // A close is never refused, not even for a task that was finished or skipped meanwhile.
        boolean named = taskId != null && (!operation.closes() || fitting.stream().anyMatch(t -> t.getId().equals(taskId)));
        WorkOrderTask task = pick(fitting, openedFor, named ? taskId : null);
        if (task != null) return task;
        if (operation.closes()) return ofSlot.stream().filter(t -> t.getId().equals(openedFor)).findFirst().orElse(null);
        if (operation == MaintenanceOperation.FEED_ONE && !slot.isHeadReady()) return null;
        if (order.getType() == WorkOrderType.RESTOCK && WorkOrderTaskType.REFILL.allows(operation) && tasks.hasRestockLine(order.getId(), slot.getId())) return null;
        throw new ConflictException(OPERATION_NOT_IN_TASKS + ": " + operation + " on column " + slot.getSlotCode()
                + " is not part of an open task of this work order (" + describe(ofSlot) + ")");
    }

    /** A bowl taken out by hand, without the gates: a REMOVE task, or CLEAR_JAM for a jammed bowl. */
    @Transactional(propagation = Propagation.MANDATORY)
    public WorkOrderTask forManualRemoval(WorkOrder order, MachineSlot slot, InventoryItem item, UUID taskId, Instant now) {
        List<WorkOrderTask> ofSlot = tasks.findForUpdateByWorkOrderAndSlot(order.getId(), slot.getId());
        WorkOrderTask task = pick(ofSlot.stream().filter(t -> t.getStatus() == WorkOrderTaskStatus.OPEN && ((t.getType() == WorkOrderTaskType.REMOVE && meant(t, item, now))
                || (t.getType() == WorkOrderTaskType.CLEAR_JAM && item.getStatus() == InventoryStatus.DISPENSE_FAILED))).toList(), null, taskId);
        if (task == null)
            throw new ConflictException(OPERATION_NOT_IN_TASKS + ": removing this " + item.getStatus() + " bowl of column " + slot.getSlotCode()
                    + " is not part of a task of this work order (" + describe(ofSlot) + ")");
        return task;
    }

    /** The reason when the person gave none: the hint of the task, a jam, or why columns are emptied in this kind of work order. */
    public static MaintenanceReason defaultReason(WorkOrder order, WorkOrderTask task) {
        if (task != null && task.getReasonHint() != null) return task.getReasonHint();
        if (task != null && task.getType() == WorkOrderTaskType.CLEAR_JAM) return MaintenanceReason.DISPENSE_FAILED;
        return order.getType() == WorkOrderType.RESTOCK ? MaintenanceReason.RESTOCK : MaintenanceReason.INSPECTION;
    }

    public static void requireNote(MaintenanceReason reason, String note) {
        if (reason == MaintenanceReason.OTHER && note == null) throw new BadRequestException("note is required when reason is OTHER");
    }

    /** The task named by taskId (it must fit), else the one the gate was opened for, else the preferred one. */
    private static WorkOrderTask pick(List<WorkOrderTask> fitting, UUID openedFor, UUID taskId) {
        if (taskId != null)
            return fitting.stream().filter(t -> t.getId().equals(taskId)).findFirst()
                    .orElseThrow(() -> new ConflictException(OPERATION_NOT_IN_TASKS + ": task " + taskId + " does not allow this operation now"));
        return fitting.stream().min(Comparator.comparingInt((WorkOrderTask t) -> t.getId().equals(openedFor) ? -1 : PREFERENCE.indexOf(t.getType()))).orElse(null);
    }

    /** The hint names the bowls of the task; DAMAGED and no hint: the person decides. */
    private static boolean meant(WorkOrderTask task, InventoryItem item, Instant now) {
        if (task.getReasonHint() == MaintenanceReason.EXPIRED)
            return item.getStatus() == InventoryStatus.EXPIRED || (item.getStatus() == InventoryStatus.AVAILABLE && !item.getBatch().getExpiresAt().isAfter(now));
        return task.getReasonHint() != MaintenanceReason.BATCH_BLOCKED || item.getBatch().isSaleBlocked();
    }

    private static String describe(List<WorkOrderTask> ofSlot) {
        if (ofSlot.isEmpty()) return "no task on this column";
        return "tasks: " + ofSlot.stream().map(t -> t.getType() + " " + t.getStatus()).collect(Collectors.joining(", "));
    }
}
