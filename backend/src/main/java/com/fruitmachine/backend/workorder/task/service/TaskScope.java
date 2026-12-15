package com.fruitmachine.backend.workorder.task.service;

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
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issues #93, #118, #125: whether a column control may be used on a column. Issue #125: every control is allowed on a column that has an
 * OPEN task or a restock line of the work order, whatever the type; the Staff keeps the counts right through the task result. A damaged-bowl
 * task needs its inspection before a gate is opened. Called after the ColumnOperationGuard, under the caller's locks; a work order with
 * {@code legacy_column_scope} has no tasks and does not ask.
 */
@Component
@RequiredArgsConstructor
public class TaskScope {
    public static final String OPERATION_NOT_IN_TASKS = "OPERATION_NOT_IN_TASKS";
    public static final String INSPECTION_REQUIRED = "INSPECTION_REQUIRED";
    /** Issue #125: the bowls of a column with a result task are counted through the result, not with the close. */
    public static final String USE_TASK_RESULT = "USE_TASK_RESULT";
    /** Issue #134 (X7): a column whose only work is a jammed bowl uses the lower gate. */
    public static final String JAM_LOWER_GATE_ONLY = "JAM_LOWER_GATE_ONLY";
    /** Preference when several tasks of the column fit and no taskId was sent: the one the history should name. */
    private static final List<WorkOrderTaskType> PREFERENCE = List.of(WorkOrderTaskType.REMOVE_JAMMED, WorkOrderTaskType.REMOVE_EXPIRED,
            WorkOrderTaskType.REMOVE_DAMAGED, WorkOrderTaskType.EMPTY_COLUMN, WorkOrderTaskType.GATE_SERVICE, WorkOrderTaskType.REFILL);

    private final WorkOrderTaskRepository tasks;

    /**
     * @param openedFor the task of the command that opened the gate a close finishes; null without one
     * @param taskId    optional, for the history only
     * @return the task named in the command's history; null when there is none (a restock line, FEED_ONE into an empty selling position, a close)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public WorkOrderTask forCommand(WorkOrder order, MachineSlot slot, MaintenanceOperation operation, UUID openedFor, UUID taskId) {
        List<WorkOrderTask> ofSlot = tasks.findForUpdateByWorkOrderAndSlot(order.getId(), slot.getId());
        List<WorkOrderTask> open = ofSlot.stream().filter(t -> t.getStatus() == WorkOrderTaskStatus.OPEN && !t.getType().retired()).toList();
        if (!operation.closes()) {
            boolean line = order.getType() == WorkOrderType.RESTOCK && tasks.hasRestockLine(order.getId(), slot.getId());
            boolean feed = operation == MaintenanceOperation.FEED_ONE && !slot.isHeadReady();
            if (open.isEmpty() && !line && !feed)
                throw new ConflictException(OPERATION_NOT_IN_TASKS + ": column " + slot.getSlotCode() + " has no open task or restock line in this work order ("
                        + describe(ofSlot) + ")");
            if (operation.opens() && operation.upper() && jamOnly(open, line))
                throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.JAM_LOWER_GATE_ONLY, java.util.Map.of("slotCode", slot.getSlotCode()),
                        JAM_LOWER_GATE_ONLY + ": ngăn " + slot.getSlotCode() + " chỉ có việc rút hộp kẹt: dùng Mở / Đóng ngăn dưới");
            if (operation.opens()) {
                var waiting = open.stream().filter(WorkOrderTask::awaitsInspection).findFirst();
                if (waiting.isPresent())
                    throw new ConflictException(INSPECTION_REQUIRED + ": record the damaged bowls of column " + slot.getSlotCode()
                            + " first (POST /work-orders/" + order.getId() + "/tasks/" + waiting.get().getId() + "/inspection)");
            }
        }
        if (taskId != null) {
            var named = open.stream().filter(t -> t.getId().equals(taskId)).findFirst();
            if (named.isPresent()) return named.get();
            // A close is never refused, not even for a task that was finished or skipped meanwhile.
            if (!operation.closes()) throw new ConflictException(OPERATION_NOT_IN_TASKS + ": task " + taskId + " is not an open task of column " + slot.getSlotCode());
        }
        var preferred = open.stream().min(Comparator.comparingInt((WorkOrderTask t) -> t.getId().equals(openedFor) ? -1 : PREFERENCE.indexOf(t.getType())));
        if (preferred.isPresent()) return preferred.get();
        return operation.closes() ? ofSlot.stream().filter(t -> t.getId().equals(openedFor)).findFirst().orElse(null) : null;
    }

    /** Issue #134 (X7): the column's OPEN tasks are all REMOVE_JAMMED and it has no restock line: no upper gate (OPEN_UPPER, OPEN_ALL). */
    public static boolean jamOnly(List<WorkOrderTask> openOfSlot, boolean restockLine) {
        return !restockLine && !openOfSlot.isEmpty() && openOfSlot.stream().allMatch(t -> t.getType() == WorkOrderTaskType.REMOVE_JAMMED);
    }

    /** Issue #125: an OPEN task of the column finishes through its result, so counts sent with a close would count the bowls twice. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean awaitsResult(WorkOrder order, MachineSlot slot) {
        return tasks.findForUpdateByWorkOrderAndSlot(order.getId(), slot.getId()).stream()
                .anyMatch(t -> t.getStatus() == WorkOrderTaskStatus.OPEN && t.getType().needsResult());
    }

    /** A bowl taken out by hand (Admin), without the gates: a task of the column whose job covers that bowl. */
    @Transactional(propagation = Propagation.MANDATORY)
    public WorkOrderTask forManualRemoval(WorkOrder order, MachineSlot slot, InventoryItem item, UUID taskId, Instant now) {
        List<WorkOrderTask> ofSlot = tasks.findForUpdateByWorkOrderAndSlot(order.getId(), slot.getId());
        List<WorkOrderTask> fitting = ofSlot.stream().filter(t -> t.getStatus() == WorkOrderTaskStatus.OPEN && covers(t, item, now)).toList();
        if (taskId != null)
            return fitting.stream().filter(t -> t.getId().equals(taskId)).findFirst()
                    .orElseThrow(() -> new ConflictException(OPERATION_NOT_IN_TASKS + ": task " + taskId + " does not cover this bowl"));
        return fitting.stream().min(Comparator.comparingInt((WorkOrderTask t) -> PREFERENCE.indexOf(t.getType())))
                .orElseThrow(() -> new ConflictException(OPERATION_NOT_IN_TASKS + ": removing this " + item.getStatus() + " bowl of column " + slot.getSlotCode()
                        + " is not part of a task of this work order (" + describe(ofSlot) + ")"));
    }

    /** The reason recorded for bowls of this task: its job, else restocking (issue #125). */
    public static MaintenanceReason defaultReason(WorkOrder order, WorkOrderTask task) {
        if (task == null) return order.getType() == WorkOrderType.RESTOCK ? MaintenanceReason.RESTOCK : MaintenanceReason.INSPECTION;
        return switch (task.getType()) {
            case REMOVE_EXPIRED -> MaintenanceReason.EXPIRED;
            case REMOVE_DAMAGED -> task.getReasonHint() == MaintenanceReason.BATCH_BLOCKED ? MaintenanceReason.BATCH_BLOCKED : MaintenanceReason.DAMAGED;
            case REMOVE_JAMMED -> MaintenanceReason.DISPENSE_FAILED;
            default -> MaintenanceReason.RESTOCK;
        };
    }

    public static void requireNote(MaintenanceReason reason, String note) {
        if (reason == MaintenanceReason.OTHER && note == null) throw new BadRequestException("note is required when reason is OTHER");
    }

    public static boolean isExpired(InventoryItem item, Instant now) {
        return item.getStatus() == InventoryStatus.EXPIRED || (item.getStatus() == InventoryStatus.AVAILABLE && !item.getBatch().getExpiresAt().isAfter(now));
    }

    /** The bowls a job is about. */
    static boolean covers(WorkOrderTask task, InventoryItem item, Instant now) {
        return switch (task.getType()) {
            case REMOVE_EXPIRED -> isExpired(item, now);
            case REMOVE_DAMAGED -> task.getReasonHint() != MaintenanceReason.BATCH_BLOCKED || item.getBatch().isSaleBlocked();
            case EMPTY_COLUMN -> item.getStatus() != InventoryStatus.DISPENSE_FAILED;
            case REMOVE_JAMMED -> item.getStatus() == InventoryStatus.DISPENSE_FAILED;
            default -> false;
        };
    }

    private static String describe(List<WorkOrderTask> ofSlot) {
        if (ofSlot.isEmpty()) return "no task on this column";
        return "tasks: " + ofSlot.stream().map(t -> t.getType() + " " + t.getStatus()).collect(Collectors.joining(", "));
    }
}
