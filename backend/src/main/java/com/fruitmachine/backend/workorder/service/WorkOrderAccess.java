package com.fruitmachine.backend.workorder.service;

import com.fruitmachine.backend.common.exception.ForbiddenException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Issue #132: only the assignee executes a work order (check-in / out, photos, checklist ticks, tasks, loads, column controls, reconcile,
 * manual removal). An Administrator takes over by reassigning the work order to themself. A caller who can see the work order
 * (WORK_ORDER_READ_ALL) but is not its assignee gets 403 NOT_ASSIGNEE; one who cannot see it gets 404, which does not reveal it exists.
 */
public final class WorkOrderAccess {
    public static final String NOT_ASSIGNEE = "NOT_ASSIGNEE";

    private WorkOrderAccess() { }

    public static boolean isAssignee(WorkOrder order, UUID actorId) {
        return order.getAssignee() != null && order.getAssignee().getId().equals(actorId);
    }

    /** 404 "Work order not found" for a caller who cannot see the work order. */
    public static void requireAssignee(WorkOrder order, UUID actorId) {
        requireAssignee(order, actorId, () -> new ResourceNotFoundException("Work order not found"));
    }

    /** @param hidden the 404 for a caller who cannot see the work order */
    public static void requireAssignee(WorkOrder order, UUID actorId, Supplier<? extends RuntimeException> hidden) {
        if (isAssignee(order, actorId)) return;
        if (!has(Permissions.WORK_ORDER_READ_ALL)) throw hidden.get();
        throw new ForbiddenException(NOT_ASSIGNEE + ": " + (order.getAssignee() == null
                ? "the work order has no assignee; assign it to yourself first"
                : "only the assignee " + order.getAssignee().getFullName() + " does this work; reassign the work order to yourself first"));
    }

    /** Authorities are loaded from the database per request. */
    static boolean has(String authority) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getAuthorities().stream().anyMatch(a -> authority.equals(a.getAuthority()));
    }
}
