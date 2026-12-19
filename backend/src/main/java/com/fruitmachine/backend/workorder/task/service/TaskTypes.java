package com.fruitmachine.backend.workorder.task.service;

import com.fruitmachine.backend.common.error.ErrorCode;
import com.fruitmachine.backend.common.error.FieldErrorItem;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.workorder.enums.WorkOrderType;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Issue #168 (FLOW-4e): the column task types each work order type accepts. RESTOCK: REMOVE_EXPIRED, EMPTY_COLUMN, REFILL; MAINTENANCE:
 * GATE_SERVICE, EMPTY_COLUMN; INCIDENT: REMOVE_JAMMED, REMOVE_DAMAGED.
 */
public final class TaskTypes {
    private static final Map<WorkOrderType, Set<WorkOrderTaskType>> ALLOWED = new EnumMap<>(Map.of(
            WorkOrderType.RESTOCK, EnumSet.of(WorkOrderTaskType.REMOVE_EXPIRED, WorkOrderTaskType.EMPTY_COLUMN, WorkOrderTaskType.REFILL),
            WorkOrderType.MAINTENANCE, EnumSet.of(WorkOrderTaskType.GATE_SERVICE, WorkOrderTaskType.EMPTY_COLUMN),
            WorkOrderType.INCIDENT, EnumSet.of(WorkOrderTaskType.REMOVE_JAMMED, WorkOrderTaskType.REMOVE_DAMAGED)));

    private TaskTypes() {
    }

    public static boolean allowed(WorkOrderType order, WorkOrderTaskType task) {
        return ALLOWED.getOrDefault(order, Set.of()).contains(task);
    }

    public static List<String> allowedNames(WorkOrderType order) {
        return ALLOWED.getOrDefault(order, Set.of()).stream().map(Enum::name).toList();
    }

    /** 400 TASK_TYPE_NOT_ALLOWED, params { workOrderType, taskType, allowed[] }, fieldErrors[field]. */
    public static void require(WorkOrderType order, WorkOrderTaskType task, String field) {
        if (allowed(order, task)) return;
        Map<String, Object> params = Map.of("workOrderType", order.name(), "taskType", task.name(), "allowed", allowedNames(order));
        String message = "TASK_TYPE_NOT_ALLOWED: a " + order + " work order takes " + String.join(", ", allowedNames(order)) + " tasks, not " + task;
        throw new BadRequestException(ErrorCode.TASK_TYPE_NOT_ALLOWED, params, message,
                List.of(FieldErrorItem.of(field, ErrorCode.TASK_TYPE_NOT_ALLOWED, params, message)));
    }
}
