package com.fruitmachine.backend.dispense.service;

import com.fruitmachine.backend.dispense.entity.DispenseCommand;
import com.fruitmachine.backend.dispense.repository.DispenseCommandRepository;
import com.fruitmachine.backend.dispense.enums.DispenseStatus;
import com.fruitmachine.backend.inventory.entity.InventoryItem;
import com.fruitmachine.backend.order.entity.Order;
import com.fruitmachine.backend.order.entity.OrderItemAllocation;
import com.fruitmachine.backend.order.enums.AllocationStatus;
import com.fruitmachine.backend.order.repository.OrderItemAllocationRepository;
import com.fruitmachine.backend.support.UnitMocks;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** createForPaidOrder and the guards of handleMachineEvent, without Spring and without a database. */
class DispenseServiceTest {
    final UUID orderId = UUID.randomUUID(), machineId = UUID.randomUUID();
    final DispenseCommandRepository commands = mock(DispenseCommandRepository.class);
    final OrderItemAllocationRepository allocations = mock(OrderItemAllocationRepository.class);
    final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    final MachineCommandGateway gateway = mock(MachineCommandGateway.class);
    final DispenseService service = UnitMocks.build(DispenseService.class, commands, allocations, events, gateway,
            Clock.fixed(Instant.parse("2026-12-25T03:00:00Z"), ZoneOffset.UTC));

    Order paidOrder() {
        var order = UnitMocks.withId(new Order(), orderId);
        ReflectionTestUtils.setField(order, "machineId", machineId);
        return order;
    }

    List<InventoryItem> reserved(int bowls) {
        var items = new ArrayList<InventoryItem>();
        for (int i = 0; i < bowls; i++) {
            var item = UnitMocks.withId(new InventoryItem(), UUID.randomUUID());
            ReflectionTestUtils.setField(item, "slotId", UUID.randomUUID());
            items.add(item);
        }
        when(allocations.findByOrderIdAndStatus(orderId, AllocationStatus.RESERVED)).thenReturn(items.stream().map(item -> {
            var allocation = new OrderItemAllocation();
            allocation.setInventoryItem(item);
            return allocation;
        }).toList());
        return items;
    }

    @Test
    void aPaidOrderGetsAPendingCommandForItsReservedBowl() {
        var bowl = reserved(1).getFirst();
        service.createForPaidOrder(paidOrder());
        var saved = ArgumentCaptor.forClass(DispenseCommand.class);
        verify(commands).save(saved.capture());
        var command = saved.getValue();
        assertThat(command.getStatus()).isEqualTo(DispenseStatus.PENDING);
        assertThat(List.of(command.getOrderId(), command.getMachineId(), command.getSlotId(), command.getInventoryItemId()))
                .containsExactly(orderId, machineId, bowl.getSlotId(), bowl.getId());
        assertThat(command.getCommandCode()).matches("[A-Za-z0-9_-]{8,39}");
        verify(events).publishEvent(any(DispenseRequestedEvent.class));
    }

    @Test
    void theMachineIsOnlyTalkedToAfterTheCommit() {
        reserved(1);
        service.createForPaidOrder(paidOrder());
        verifyNoInteractions(gateway);
    }

    @Test
    void aSecondConfirmationOfTheSameOrderCreatesNothing() {
        when(commands.existsByOrderId(orderId)).thenReturn(true);
        service.createForPaidOrder(paidOrder());
        verify(commands, never()).save(any());
        verifyNoInteractions(events, allocations);
    }

    @Test
    void anOrderWithoutAReservedBowlGetsNoCommand() {
        reserved(0);
        service.createForPaidOrder(paidOrder());
        verify(commands, never()).save(any());
        verifyNoInteractions(events);
    }

    @Test
    void everyReservedBowlHasItsOwnCommandCode() {
        reserved(20);
        service.createForPaidOrder(paidOrder());
        var saved = ArgumentCaptor.forClass(DispenseCommand.class);
        verify(commands, times(20)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(DispenseCommand::getCommandCode).doesNotHaveDuplicates();
        assertThat(IntStream.range(0, 20).mapToObj(i -> saved.getAllValues().get(i).getInventoryItemId())).doesNotHaveDuplicates();
    }

    @Test
    void aReportWithoutACommandCodeIsUnknown() {
        assertThat(service.handleMachineEvent("FV-001", DispenseService.EVENT_COMPLETED, null)).isEqualTo(DispenseService.Outcome.UNKNOWN_COMMAND);
        verifyNoInteractions(events);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "CMD-unknown"})
    void aReportForAnUnknownCommandChangesNothing(String code) {
        assertThat(service.handleMachineEvent("FV-001", DispenseService.EVENT_COMPLETED, code)).isEqualTo(DispenseService.Outcome.UNKNOWN_COMMAND);
        verify(commands, never()).findForUpdateById(any());
    }
}
