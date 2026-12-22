package com.fruitmachine.backend.workorder.task.service;

import com.fruitmachine.backend.workorder.service.WorkOrderChanges;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.machine.repository.MachineSlotRepository;
import com.fruitmachine.backend.workorder.entity.WorkOrderEvent;
import com.fruitmachine.backend.workorder.enums.WorkOrderEventType;
import com.fruitmachine.backend.workorder.enums.WorkOrderStatus;
import com.fruitmachine.backend.workorder.repository.WorkOrderEventRepository;
import com.fruitmachine.backend.workorder.repository.WorkOrderRepository;
import com.fruitmachine.backend.workorder.task.entity.WorkOrderTask;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskStatus;
import com.fruitmachine.backend.workorder.task.repository.WorkOrderTaskRepository;
import java.time.Instant;
import java.util.EnumSet;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issue #93: progress of tasks, in the transaction that changed the stock or the gate (lock order: Slot, InventoryItems, then tasks).
 * Removals are counted once on the task they were done for; after any change in a slot the OPEN tasks of that slot in IN_PROGRESS
 * work orders whose condition now holds become DONE automatically (done_by NULL, TASK_DONE history row without actor).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskProgress {
    private final WorkOrderTaskRepository tasks;
    private final WorkOrderRepository workOrders;
    private final WorkOrderEventRepository history;
    private final MachineSlotRepository slots;
    private final WorkOrderChanges changes;

    /** {@code count} bowls were removed for the task (a maintenance command applied once, or a manual removal). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void removed(UUID taskId, int count) {
        if (taskId == null || count <= 0) return;
        WorkOrderTask task = tasks.findForUpdateById(taskId).orElse(null);
        if (task == null) return;
        task.setRemovedCount(task.getRemovedCount() + count);
        tasks.flush();
        workOrders.findById(task.getWorkOrderId()).ifPresent(changes::changed);
    }

    /** Re-evaluates the automatic condition of the OPEN tasks of a slot whose stock, column or gate just changed. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void slotChanged(UUID slotId, Instant now) {
        var open = tasks.findOpenForUpdateBySlot(slotId, EnumSet.of(WorkOrderStatus.IN_PROGRESS));
        if (open.isEmpty()) return;
        MachineSlot slot = slots.findById(slotId).orElseThrow();
        var counts = tasks.countSlot(slotId, now);
        for (WorkOrderTask task : open) {
            if (!TaskConditions.met(task, counts, slot, tasks.restockLinesLoaded(task.getWorkOrderId(), slotId))) continue;
            task.setStatus(WorkOrderTaskStatus.DONE);
            task.setDoneAt(now);
            task.setDoneBy(null);
            tasks.flush();
            var event = new WorkOrderEvent();
            event.setWorkOrderId(task.getWorkOrderId());
            event.setType(WorkOrderEventType.TASK_DONE);
            var order = workOrders.findById(task.getWorkOrderId());
            WorkOrderStatus status = order.map(w -> w.getStatus()).orElse(null);
            event.setStatusBefore(status);
            event.setStatusAfter(status);
            event.setDetails(JsonNodeFactory.instance.objectNode().put("taskId", task.getId().toString()).put("type", task.getType().name())
                    .put("slotCode", slot.getSlotCode()).put("automatic", true).put("removedCount", task.getRemovedCount()));
            history.save(event);
            order.ifPresent(changes::changed);
            log.info("Work order task {} ({} on column {}) met automatically", task.getId(), task.getType(), slot.getSlotCode());
        }
    }
}
