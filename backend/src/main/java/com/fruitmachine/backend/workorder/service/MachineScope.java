package com.fruitmachine.backend.workorder.service;

import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.security.user.AuthenticatedUser;
import com.fruitmachine.backend.workorder.enums.WorkOrderStatus;
import com.fruitmachine.backend.workorder.repository.WorkOrderRepository;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issue #136 (X4): the machines whose stock and orders the caller may read. A holder of WORK_ORDER_READ_ALL (Admin) reads every machine; anyone
 * else (Staff) only the machines of work orders assigned to them that are ASSIGNED, ACCEPTED or IN_PROGRESS. Evaluated per call, never
 * cached: an assignment or a check-out changes it at once.
 */
@Component
@RequiredArgsConstructor
public class MachineScope {
    public static final Set<WorkOrderStatus> OPEN = EnumSet.of(WorkOrderStatus.ASSIGNED, WorkOrderStatus.ACCEPTED, WorkOrderStatus.IN_PROGRESS);

    private final WorkOrderRepository workOrders;

    /** Empty: every machine (WORK_ORDER_READ_ALL); otherwise the caller's machines (possibly none). */
    @Transactional(readOnly = true)
    public Optional<Set<UUID>> current() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getAuthorities().stream().anyMatch(a -> Permissions.WORK_ORDER_READ_ALL.equals(a.getAuthority())))
            return Optional.empty();
        if (authentication == null || !(authentication.getPrincipal() instanceof AuthenticatedUser user)) return Optional.of(Set.of());
        return Optional.of(new HashSet<>(workOrders.findMachineIdsByAssigneeAndStatusIn(user.getId(), OPEN)));
    }

    public boolean allows(UUID machineId) {
        return current().map(scope -> machineId != null && scope.contains(machineId)).orElse(true);
    }

    /** 404 "Machine not found" for a machine out of the caller's scope (the same answer as a machine that does not exist). */
    public void require(UUID machineId) {
        if (!allows(machineId)) throw new ResourceNotFoundException("Machine not found");
    }
}
