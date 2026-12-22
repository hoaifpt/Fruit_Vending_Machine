package com.fruitmachine.backend.workorder.service;

import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.enums.WorkOrderStatus;
import com.fruitmachine.backend.workorder.repository.WorkOrderRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Issue #89: a physical column operation (a column control or a manual removal) needs an IN_PROGRESS work
 * order of the same machine. Issue #132: only its assignee does it (an Administrator reassigns the work order to themself first); the
 * command or history row records the actor. The permission of each path (MAINTENANCE_COMMAND_EXECUTE, INVENTORY_REMOVE_EXECUTE) is
 * checked before, by method security.
 */
@Component
@RequiredArgsConstructor
public class ColumnOperationGuard {
    public static final String WORK_ORDER_REQUIRED = "WORK_ORDER_REQUIRED";
    public static final String WORK_ORDER_OTHER_MACHINE = "WORK_ORDER_OTHER_MACHINE";
    public static final String WORK_ORDER_NOT_IN_PROGRESS = "WORK_ORDER_NOT_IN_PROGRESS";

    private final WorkOrderRepository workOrders;

    /**
     * @return the work order the operation is done under
     * @throws BadRequestException 400 WORK_ORDER_REQUIRED without workOrderId
     * @throws ResourceNotFoundException 404 when the work order does not exist or the actor cannot see it
     * @throws com.fruitmachine.backend.common.exception.ForbiddenException 403 NOT_ASSIGNEE when the actor sees it but is not its assignee
     * @throws ConflictException 409 WORK_ORDER_OTHER_MACHINE, WORK_ORDER_NOT_IN_PROGRESS
     */
    public WorkOrder require(UUID workOrderId, UUID machineId, UUID actorId) {
        if (workOrderId == null)
            throw new BadRequestException(WORK_ORDER_REQUIRED + ": column operations are done under an IN_PROGRESS work order of the machine (workOrderId)");
        WorkOrder order = workOrders.findById(workOrderId).orElseThrow(() -> new ResourceNotFoundException("Work order not found"));
        WorkOrderAccess.requireAssignee(order, actorId);
        if (machineId == null || !order.getMachineId().equals(machineId))
            throw new ConflictException(WORK_ORDER_OTHER_MACHINE + ": the work order belongs to another machine");
        if (order.getStatus() != WorkOrderStatus.IN_PROGRESS)
            throw new ConflictException(WORK_ORDER_NOT_IN_PROGRESS + ": the work order is " + order.getStatus() + "; start it first");
        return order;
    }

    public static boolean isAssignee(WorkOrder order, UUID actorId) {
        return WorkOrderAccess.isAssignee(order, actorId);
    }
}
