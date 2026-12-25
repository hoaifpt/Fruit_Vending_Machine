package com.fruitmachine.backend.workorder.service;

import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ForbiddenException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.dispense.repository.DispenseCommandRepository;
import com.fruitmachine.backend.machine.entity.Machine;
import com.fruitmachine.backend.machine.enums.MachineStatus;
import com.fruitmachine.backend.machine.repository.MachineRepository;
import com.fruitmachine.backend.machine.service.MachineService;
import com.fruitmachine.backend.order.repository.OrderRepository;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.support.UnitMocks;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.user.enums.UserStatus;
import com.fruitmachine.backend.user.repository.UserRepository;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.enums.WorkOrderStatus;
import com.fruitmachine.backend.workorder.enums.WorkOrderType;
import com.fruitmachine.backend.workorder.repository.WorkOrderRepository;
import com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskSummary;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Every reason why a check-in is refused, without Spring and without a database: the work order, the machine and the photo stay as they were.
 * The accepted check-in is tested with the database (WorkOrderCheckInOutIntegrationTest, WorkOrderIntegrationTest).
 */
class WorkOrderCheckInTest {
    final UUID id = UUID.randomUUID(), machineId = UUID.randomUUID(), staffId = UUID.randomUUID();
    final WorkOrderRepository workOrders = mock(WorkOrderRepository.class);
    final MachineRepository machines = mock(MachineRepository.class);
    final OrderRepository orders = mock(OrderRepository.class);
    final DispenseCommandRepository dispenses = mock(DispenseCommandRepository.class);
    final UserRepository users = mock(UserRepository.class);
    final MachineService machineService = mock(MachineService.class);
    final WorkOrderService service = UnitMocks.build(WorkOrderService.class, workOrders, machines, orders, dispenses, users, machineService,
            Clock.fixed(Instant.parse("2026-12-25T03:00:00Z"), ZoneOffset.UTC));
    final Machine machine = UnitMocks.withId(new Machine(), machineId);
    final WorkOrder order = UnitMocks.withId(new WorkOrder(), id);
    final User staff = UnitMocks.withId(new User(), staffId);

    @BeforeEach
    void anAcceptedWorkOrder() {
        UnitMocks.signIn(UnitMocks.principal(staffId, UserStatus.ACTIVE, "ROLE_STAFF"));
        machine.setStatus(MachineStatus.ACTIVE);
        order.setCode("WO-1");
        order.setType(WorkOrderType.MAINTENANCE);
        order.setStatus(WorkOrderStatus.ACCEPTED);
        order.setAssignee(staff);
        ReflectionTestUtils.setField(order, "version", 3L);
        when(users.findById(staffId)).thenReturn(Optional.of(staff));
        when(workOrders.findMachineIdById(id)).thenReturn(Optional.of(machineId));
        when(workOrders.findForUpdateById(id)).thenReturn(Optional.of(order));
        when(machines.findForUpdateById(machineId)).thenReturn(Optional.of(machine));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    void refused(Class<? extends RuntimeException> type, String code, Long version, Boolean stopMachine) {
        WorkOrderStatus before = order.getStatus();
        assertThatThrownBy(() -> service.checkIn(id, null, version, stopMachine, o -> {
            throw new AssertionError("the photo must not be stored");
        })).isInstanceOf(type).hasMessageStartingWith(code);
        assertThat(order.getStatus()).isEqualTo(before);
        assertThat(order.getCheckedInAt()).isNull();
        verifyNoInteractions(machineService);
    }

    @ParameterizedTest
    @EnumSource(value = WorkOrderStatus.class, mode = EnumSource.Mode.EXCLUDE, names = "ACCEPTED")
    void onlyAnAcceptedWorkOrderIsCheckedInTo(WorkOrderStatus status) {
        order.setStatus(status);
        refused(ConflictException.class, WorkOrderService.INVALID_TRANSITION, null, null);
    }

    @Test
    void aStaleVersionIsRefused() {
        refused(ConflictException.class, WorkOrderService.STALE_VERSION, 2L, null);
    }

    @Test
    void theWorkOfSomebodyElseIsNotVisibleToStaff() {
        order.setAssignee(UnitMocks.withId(new User(), UUID.randomUUID()));
        refused(ResourceNotFoundException.class, "Work order not found", null, null);
    }

    @Test
    void anAdministratorWhoIsNotTheAssigneeIsToldSo() {
        UnitMocks.signIn(UnitMocks.principal(staffId, UserStatus.ACTIVE, Permissions.WORK_ORDER_READ_ALL));
        var other = UnitMocks.withId(new User(), UUID.randomUUID());
        other.setFullName("An");
        order.setAssignee(other);
        refused(ForbiddenException.class, "NOT_ASSIGNEE", null, null);
    }

    @Test
    void anUnknownWorkOrderIsNotFound() {
        when(workOrders.findMachineIdById(id)).thenReturn(Optional.empty());
        refused(ResourceNotFoundException.class, "Work order not found", null, null);
    }

    @Test
    void anInactiveMachineIsNotWorkedOn() {
        machine.setStatus(MachineStatus.INACTIVE);
        refused(ConflictException.class, WorkOrderService.MACHINE_INACTIVE, null, null);
    }

    @Test
    void aCustomerOrderFinishesFirst() {
        when(orders.existsByMachineIdAndStatusIn(eq(machineId), any())).thenReturn(true);
        refused(ConflictException.class, WorkOrderService.MACHINE_HAS_ACTIVE_ORDERS, null, null);
    }

    @Test
    void aRunningDispenseFinishesFirst() {
        when(dispenses.existsByMachineIdAndStatusIn(eq(machineId), any())).thenReturn(true);
        refused(ConflictException.class, WorkOrderService.MACHINE_COMMAND_IN_PROGRESS, null, null);
    }

    @Test
    void anIncidentWithColumnWorkMustStopTheMachine() {
        order.setType(WorkOrderType.INCIDENT);
        var hooks = mock(WorkOrderTaskHooks.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<WorkOrderTaskHooks> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(hooks);
        when(hooks.summaries(any())).thenReturn(Map.of(id, new WorkOrderTaskSummary(1, 0, 0)));
        ReflectionTestUtils.setField(service, "taskHooks", provider);
        refused(ConflictException.class, WorkOrderService.STOP_MACHINE_REQUIRED, null, false);
    }
}
