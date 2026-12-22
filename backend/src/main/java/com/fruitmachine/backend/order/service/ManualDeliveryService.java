package com.fruitmachine.backend.order.service;

import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.inventory.entity.InventoryItem;
import com.fruitmachine.backend.inventory.entity.InventoryTransaction;
import com.fruitmachine.backend.inventory.enums.InventoryStatus;
import com.fruitmachine.backend.inventory.enums.InventoryTransactionType;
import com.fruitmachine.backend.inventory.repository.InventoryTransactionRepository;
import com.fruitmachine.backend.order.entity.Order;
import com.fruitmachine.backend.order.entity.OrderItemAllocation;
import com.fruitmachine.backend.order.enums.AllocationStatus;
import com.fruitmachine.backend.order.enums.OrderStatus;
import com.fruitmachine.backend.order.event.OrderHandedOverEvent;
import com.fruitmachine.backend.order.repository.OrderItemAllocationRepository;
import com.fruitmachine.backend.order.repository.OrderRepository;
import com.fruitmachine.backend.payment.enums.PaymentStatus;
import com.fruitmachine.backend.payment.refund.event.RefundCandidateCheckEvent;
import com.fruitmachine.backend.user.entity.User;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issue #116: a jammed bowl handed to the customer whose order it was reserved for. The caller takes the bowl out (CLOSE_LOWER or by hand) and
 * owns the transaction. Lock order: Order (here, before everything else, as in refunds), then Slot and InventoryItem (the caller).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ManualDeliveryService {
    public static final String HAND_OVER_NOT_ALLOWED = "HAND_OVER_NOT_ALLOWED";
    /** inventory_transactions.reason of the SALE; the work log counts these. */
    public static final String HISTORY_REASON = "HANDED_OVER";

    private final OrderRepository orders;
    private final OrderItemAllocationRepository allocations;
    private final InventoryTransactionRepository history;
    private final EntityManager entityManager;
    private final ApplicationEventPublisher events;

    /** The order, locked until the end of the transaction; empty when there is none. A refund waits for it. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Order> lock(UUID orderId) {
        return orders.findForUpdateById(orderId);
    }

    /** At the request: also refuses an expired bowl, which is never given to a customer. Nothing is locked. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireAllowed(UUID orderId, InventoryItem bowl, Instant now) {
        if (!bowl.getBatch().getExpiresAt().isAfter(now)) throw notAllowed("the bowl has expired");
        requireAllowed(orders.findById(orderId), bowl);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void requireAllowed(Optional<Order> order, InventoryItem bowl) {
        if (order.isEmpty() || !allowed(order.get(), bowl)) throw notAllowed("only the jammed bowl of a paid order that is DISPENSE_FAILED and not refunded can be "
                + "handed over, to that order");
    }

    /** The bowl is jammed, was reserved for this order, and the money of the order is still here. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean allowed(Order order, InventoryItem bowl) {
        return bowl.getStatus() == InventoryStatus.DISPENSE_FAILED && order.getStatus() == OrderStatus.DISPENSE_FAILED
                && allocation(order, bowl).isPresent() && payingPaymentIsHere(order.getId());
    }

    /**
     * The bowl is sold and the order COMPLETED by {@code actor}. The caller holds the locks, has checked {@link #allowed} and counts the bowl
     * on its task.
     *
     * @param reference what took the bowl out (command, task or work order), as for a removal
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void deliver(Order order, InventoryItem bowl, UUID machineId, UUID reference, User actor, Instant now) {
        allocation(order, bowl).orElseThrow().setStatus(AllocationStatus.DISPENSED);
        bowl.setStatus(InventoryStatus.SOLD);
        bowl.setSoldAt(notBefore(now, bowl.getLoadedAt()));
        var event = new InventoryTransaction();
        event.setInventoryItem(bowl);
        event.setMachineId(machineId);
        event.setSlotId(bowl.getSlotId());
        event.setType(InventoryTransactionType.SALE);
        event.setReferenceId(reference);
        event.setPerformedBy(actor);
        event.setReason(HISTORY_REASON);
        event.setStatusBefore(InventoryStatus.DISPENSE_FAILED);
        event.setStatusAfter(InventoryStatus.SOLD);
        history.save(event);
        OrderTransitions.deliverManually(order, actor, notBefore(now, order.getPaidAt()));
        entityManager.flush();
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.ORDER, order.getId(), machineId));
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.REFUND, order.getId(), machineId));
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.INVENTORY, bowl.getSlotId(), machineId));
        events.publishEvent(new OrderHandedOverEvent(order.getId(), actor.getId()));
        // As after a normal delivery: a duplicate payment becomes a refund candidate only now (issue #106).
        events.publishEvent(new RefundCandidateCheckEvent(order.getId()));
        log.info("Order {} delivered by hand: its jammed bowl was given to the customer", order.getOrderCode());
    }

    private Optional<OrderItemAllocation> allocation(Order order, InventoryItem bowl) {
        return allocations.findByOrderIdAndStatus(order.getId(), AllocationStatus.RESERVED).stream()
                .filter(a -> a.getInventoryItem().getId().equals(bowl.getId())).findFirst();
    }

    /** The first money that arrived paid the order (as in the refund rules); refunds lock the order first, so under its lock this is final. */
    private boolean payingPaymentIsHere(UUID orderId) {
        List<PaymentStatus> paid = entityManager.createQuery("select p.status from Payment p where p.order.id = :order and p.status in (:paid)"
                        + " order by p.paidAt asc nulls last, p.id", PaymentStatus.class)
                .setParameter("order", orderId).setParameter("paid", List.of(PaymentStatus.SUCCESS, PaymentStatus.REFUNDED)).setMaxResults(1).getResultList();
        return !paid.isEmpty() && paid.getFirst() == PaymentStatus.SUCCESS;
    }

    public static ConflictException notAllowed(String why) {
        return new ConflictException(HAND_OVER_NOT_ALLOWED + ": " + why);
    }

    private static Instant notBefore(Instant candidate, Instant floor) {
        return floor != null && candidate.isBefore(floor) ? floor : candidate;
    }
}
