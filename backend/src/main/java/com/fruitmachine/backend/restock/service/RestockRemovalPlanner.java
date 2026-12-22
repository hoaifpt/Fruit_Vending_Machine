package com.fruitmachine.backend.restock.service;

import com.fruitmachine.backend.restock.dto.RestockSuggestionResponse;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.service.WorkOrderTaskHooks;
import com.fruitmachine.backend.workorder.task.entity.WorkOrderTask;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskStatus;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType;
import com.fruitmachine.backend.workorder.task.repository.WorkOrderTaskRepository;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issue #130: a column that must be emptied before loading always has its removal task in the restock work order. A column needs emptying
 * when the suggestion rule for it is EMPTY_THEN_LOAD (expired, failed, expiring-today, off-sale or blocking head bowls). Applied when a line
 * is added and at check-in; reads never add tasks.
 */
@Component
@RequiredArgsConstructor
public class RestockRemovalPlanner {
    public static final String INSTRUCTIONS = "Xả ngăn trước khi nạp";
    /** The tasks whose result takes the column's bowls out. */
    public static final Set<WorkOrderTaskType> REMOVAL = EnumSet.of(WorkOrderTaskType.EMPTY_COLUMN, WorkOrderTaskType.REMOVE_EXPIRED,
            WorkOrderTaskType.REMOVE_DAMAGED);
    private static final List<WorkOrderTaskType> PREFERENCE = List.of(WorkOrderTaskType.EMPTY_COLUMN, WorkOrderTaskType.REMOVE_EXPIRED,
            WorkOrderTaskType.REMOVE_DAMAGED);
    private static final List<WorkOrderTaskStatus> STATUS_PREFERENCE = List.of(WorkOrderTaskStatus.OPEN, WorkOrderTaskStatus.DONE,
            WorkOrderTaskStatus.SKIPPED);

    private final RestockSuggestionService suggestions;
    private final WorkOrderTaskRepository tasks;
    private final ObjectProvider<WorkOrderTaskHooks> hooks;

    /** The columns of the machine that must be emptied before loading. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Set<UUID> toEmpty(UUID machineId) {
        return suggestions.compute(machineId).slots().stream().filter(s -> s.suggestedAction() == RestockSuggestionResponse.Action.EMPTY_THEN_LOAD)
                .map(RestockSuggestionResponse.SlotSuggestion::slotId).collect(Collectors.toSet());
    }

    /**
     * Adds the EMPTY_COLUMN task (system) to a locked work order when the column needs emptying and has no OPEN or DONE removal task.
     *
     * @param toEmpty  {@link #toEmpty} of the order's machine
     * @param strict   an assignee who cannot operate the machine is a 400; otherwise the task is left out
     * @return whether the column will be emptied in this work order (it needs it and has, or now got, its removal task)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean ensure(WorkOrder order, UUID slotId, Set<UUID> toEmpty, boolean strict) {
        if (!toEmpty.contains(slotId)) return false;
        boolean present = tasks.findByWorkOrder(order.getId()).stream()
                .anyMatch(t -> t.getSlotId().equals(slotId) && REMOVAL.contains(t.getType()) && t.getStatus() != WorkOrderTaskStatus.SKIPPED);
        return present || hooks.getObject().addSystemTask(order, slotId, WorkOrderTaskType.EMPTY_COLUMN, INSTRUCTIONS, strict);
    }

    /** Issue #146: an EMPTY_COLUMN task by the caller (the rules of POST /work-orders/{id}/tasks); nothing when the work order has one already. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void emptyByCaller(WorkOrder order, UUID slotId) {
        hooks.getObject().addTaskByCaller(order, slotId, WorkOrderTaskType.EMPTY_COLUMN);
    }

    /** Issue #146: the work order empties the column itself (an OPEN or DONE EMPTY_COLUMN task, by the system or the Administrator). */
    public boolean emptiedHere(WorkOrder order, UUID slotId) {
        return hooks.getObject().emptiesSlot(order.getId(), slotId);
    }

    /** The removal task shown for a column: OPEN first, then DONE, then SKIPPED; EMPTY_COLUMN before the others. */
    public static Optional<WorkOrderTask> removalTask(Collection<WorkOrderTask> ofSlot) {
        return ofSlot.stream().filter(t -> REMOVAL.contains(t.getType()))
                .min(Comparator.comparingInt((WorkOrderTask t) -> STATUS_PREFERENCE.indexOf(t.getStatus())).thenComparingInt(t -> PREFERENCE.indexOf(t.getType())));
    }
}
