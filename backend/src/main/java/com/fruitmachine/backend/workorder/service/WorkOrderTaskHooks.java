package com.fruitmachine.backend.workorder.service;

import com.fruitmachine.backend.alert.entity.Alert;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskSummary;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/** Issue #93: what WorkOrderService needs from the task feature (implemented by WorkOrderTaskService; resolved lazily to avoid a cycle). */
public interface WorkOrderTaskHooks {
    /**
     * Default tasks for an alert handled by the work order (PRODUCT_EXPIRED → REMOVE_EXPIRED, DISPENSE_FAILED → REMOVE_JAMMED, on the
     * alert's slot). {@code actor} null: added by the system. {@code strict}: an assignee
     * who cannot operate the machine is a 400; otherwise the defaults are left out.
     */
    void alertDefaults(WorkOrder order, Alert alert, User actor, boolean strict);

    /** Issue #114: one REMOVE_DAMAGED task (BATCH_BLOCKED, issue #125) per slot on a work order the system just created. */
    void recallBatch(WorkOrder order, Collection<UUID> slotIds, String instructions);

    /**
     * Issue #130: adds one task of the system (created_by null) to a locked work order unless it already has one of that type on the slot.
     * {@code strict}: an assignee who cannot operate the machine is a 400; otherwise the task is left out (logged).
     *
     * @return whether the task was added
     */
    boolean addSystemTask(WorkOrder order, UUID slotId, com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType type, String instructions, boolean strict);

    /**
     * Issue #146: adds a task by the current user with the rules of POST /work-orders/{id}/tasks (slot of the machine, assignee may operate, usable
     * type); nothing when the work order already has one of that type on the slot.
     */
    void addTaskByCaller(WorkOrder order, UUID slotId, com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType type);

    /** Issue #146: whether the work order empties the slot itself: an EMPTY_COLUMN task of it that is OPEN or DONE (by anyone). */
    boolean emptiesSlot(UUID workOrderId, UUID slotId);

    Map<UUID, WorkOrderTaskSummary> summaries(Collection<UUID> workOrderIds);

    boolean hasTasks(UUID workOrderId);
}
