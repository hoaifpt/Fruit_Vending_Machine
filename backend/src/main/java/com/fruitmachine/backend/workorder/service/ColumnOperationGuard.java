package com.fruitmachine.backend.workorder.service;

import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.enums.WorkOrderStatus;
import com.fruitmachine.backend.workorder.repository.WorkOrderRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Issue #89: a physical column operation (REMOVE_ITEM, EMPTY_COLUMN, OPEN_REFILL, CLOSE_REFILL, manual removal) needs an IN_PROGRESS work
 * order of the same machine. Issue #104: it is allowed to the assignee and to managers (WORK_ORDER_MANAGE, i.e. Admin); the command or
 * history row always records the real actor. The permission of each path (MAINTENANCE_COMMAND_EXECUTE, INVENTORY_REMOVE_EXECUTE) is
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
     * @throws ResourceNotFoundException 404 when the work order does not exist or the actor is neither its assignee nor a manager
     * @throws ConflictException 409 WORK_ORDER_OTHER_MACHINE, WORK_ORDER_NOT_IN_PROGRESS
     */
    public WorkOrder require(UUID workOrderId, UUID machineId, UUID actorId) {
        if (workOrderId == null)
            throw new BadRequestException(WORK_ORDER_REQUIRED + ": column operations are done under an IN_PROGRESS work order of the machine (workOrderId)");
        WorkOrder order = workOrders.findById(workOrderId).filter(w -> mayOperate(w, actorId))
                .orElseThrow(() -> new ResourceNotFoundException("Work order not found"));
        if (machineId == null || !order.getMachineId().equals(machineId))
            throw new ConflictException(WORK_ORDER_OTHER_MACHINE + ": the work order belongs to another machine");
        if (order.getStatus() != WorkOrderStatus.IN_PROGRESS)
            throw new ConflictException(WORK_ORDER_NOT_IN_PROGRESS + ": the work order is " + order.getStatus() + "; start it first");
        return order;
    }

    /** The assignee, or a caller holding WORK_ORDER_MANAGE (authorities are loaded from the database per request). */
    public static boolean mayOperate(WorkOrder order, UUID actorId) {
        if (isAssignee(order, actorId)) return true;
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null
                && authentication.getAuthorities().stream().anyMatch(a -> Permissions.WORK_ORDER_MANAGE.equals(a.getAuthority()));
    }

    public static boolean isAssignee(WorkOrder order, UUID actorId) {
        return order.getAssignee() != null && order.getAssignee().getId().equals(actorId);
    }
}
