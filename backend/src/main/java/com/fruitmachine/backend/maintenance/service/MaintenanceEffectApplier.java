package com.fruitmachine.backend.maintenance.service;

import com.fruitmachine.backend.maintenance.entity.MaintenanceCommandLoad;
import com.fruitmachine.backend.maintenance.enums.MaintenanceOperation;
import com.fruitmachine.backend.maintenance.repository.MaintenanceCommandLoadRepository;
import com.fruitmachine.backend.maintenance.repository.MaintenanceCommandRepository;
import com.fruitmachine.backend.product.entity.ProductBatch;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.restock.service.RestockLoads;
import com.fruitmachine.backend.workorder.task.service.TaskProgress;
import org.springframework.context.ApplicationEventPublisher;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Pageable;
import com.fruitmachine.backend.order.entity.Order;
import com.fruitmachine.backend.order.service.ManualDeliveryService;
import com.fruitmachine.backend.inventory.entity.InventoryItem;
import com.fruitmachine.backend.inventory.entity.InventoryTransaction;
import com.fruitmachine.backend.inventory.enums.InventoryStatus;
import com.fruitmachine.backend.inventory.enums.InventoryTransactionType;
import com.fruitmachine.backend.inventory.repository.InventoryItemRepository;
import com.fruitmachine.backend.inventory.repository.InventoryTransactionRepository;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.machine.repository.MachineSlotRepository;
import com.fruitmachine.backend.maintenance.entity.MaintenanceCommand;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * What a COMPLETED (or reconciled DONE) control did (issues #64, #91, #118). Opening only sets the gate flags; closing clears them and books what
 * the person entered: bowls taken out (REMOVED, one history row each, reference = command id, actor = requester), a jammed bowl handed to its
 * customer (SOLD), or the loads of restock lines. Lock order: Order, Product, Batch, Slot, InventoryItems in id order. Machine and slot status
 * never change.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MaintenanceEffectApplier {
    /** Bowls a maintenance action may take out: present in the column and not promised to a customer. */
    public static final Set<InventoryStatus> REMOVABLE = EnumSet.of(InventoryStatus.AVAILABLE, InventoryStatus.EXPIRED, InventoryStatus.DISPENSE_FAILED);
    static final Set<InventoryStatus> PHYSICAL = EnumSet.of(InventoryStatus.AVAILABLE, InventoryStatus.RESERVED, InventoryStatus.EXPIRED,
            InventoryStatus.DISPENSE_FAILED);
    static final Set<MaintenanceOperation> CLOSES = EnumSet.of(MaintenanceOperation.CLOSE_LOWER, MaintenanceOperation.CLOSE_UPPER, MaintenanceOperation.CLOSE_ALL);
    static final Set<MaintenanceOperation> OPENS = EnumSet.of(MaintenanceOperation.OPEN_LOWER, MaintenanceOperation.OPEN_UPPER, MaintenanceOperation.OPEN_ALL);
    private static final Comparator<InventoryItem> JAMMED_FIRST = Comparator.comparingInt(i -> i.getStatus() == InventoryStatus.DISPENSE_FAILED ? 0 : 1);

    /** The refusals changed nothing: the hand-over (issue #116) or the loads (issue #118) are no longer possible; {@code why} starts with a code. */
    public enum Result { APPLIED, HAND_OVER_REFUSED, LOADS_REFUSED,
        /** A later close of the same gate was booked already: booking this one too would count the same bowls twice. */
        SUPERSEDED }

    public record Effect(Result result, String why) {
        static final Effect APPLIED = new Effect(Result.APPLIED, null);
    }

    private final MachineSlotRepository slots;
    private final InventoryItemRepository items;
    private final InventoryTransactionRepository history;
    private final MaintenanceCommandRepository commands;
    private final MaintenanceCommandLoadRepository commandLoads;
    private final TaskProgress taskProgress;
    private final ManualDeliveryService handOver;
    private final RestockLoads restockLoads;
    private final com.fruitmachine.backend.order.repository.OrderItemAllocationRepository allocations;
    private final ApplicationEventPublisher events;

    /** Issue #168 (FLOW-4b): history reason of a jammed bowl put back into the selling position. */
    public static final String JAM_CLEARED = "JAM_CLEARED";

    @Transactional(propagation = Propagation.MANDATORY)
    public Effect apply(MaintenanceCommand command, Instant now) {
        if (command.getSlotId() == null) return Effect.APPLIED;
        Effect effect = command.getOperation().closes() ? close(command, now) : open(command, now);
        // Issue #93: the removal counts once on the command's task; the slot's OPEN tasks may now be met.
        if (effect.result() == Result.APPLIED) {
            if (command.getRemovedCount() != null) taskProgress.removed(command.getTaskId(), command.getRemovedCount());
            taskProgress.slotChanged(command.getSlotId(), now);
        }
        return effect;
    }

    /** OPEN_*: the gates it moved, except those a later close already closed (a late report). FEED_ONE: a bowl lies in the selling position. */
    private Effect open(MaintenanceCommand command, Instant now) {
        MachineSlot slot = lockSlot(command);
        var before = ColumnState.of(slot);
        if (command.getOperation() == MaintenanceOperation.FEED_ONE) {
            slot.setHeadReady(true);
        } else {
            var closed = commands.findClosesAfter(command.getId(), CLOSES);
            boolean lower = command.getOperation().lower() && closed.stream().noneMatch(MaintenanceOperation::lower);
            boolean upper = command.getOperation().upper() && closed.stream().noneMatch(MaintenanceOperation::upper);
            slot.setGates(slot.isLowerOpen() || lower, slot.isUpperOpen() || upper, now);
        }
        slots.flush();
        announce(before, slot, command);
        return Effect.APPLIED;
    }

    private Effect close(MaintenanceCommand command, Instant now) {
        MaintenanceOperation operation = command.getOperation();
        if (commands.findClosesAfter(command.getId(), CLOSES).stream().anyMatch(c -> (c.lower() && operation.lower()) || (c.upper() && operation.upper())))
            return new Effect(Result.SUPERSEDED, "a later close of this gate was booked");
        Order order = command.getHandedToOrderId() == null ? null : handOver.lock(command.getHandedToOrderId()).orElseThrow();
        List<MaintenanceCommandLoad> loads = operation == MaintenanceOperation.CLOSE_UPPER ? commandLoads.findByCommandIdOrderByPosition(command.getId()) : List.of();
        Map<UUID, ProductBatch> batches = restockLoads.lock(loads);
        MachineSlot slot = lockSlot(command);
        var before = ColumnState.of(slot);

        int taken = 0;
        boolean putBack = false;
        if (order != null) {
            InventoryItem jammed = jammedBowl(slot.getId(), order, true).orElse(null);
            if (jammed == null) return new Effect(Result.HAND_OVER_REFUSED, ManualDeliveryService.HAND_OVER_NOT_ALLOWED);
            handOver.deliver(order, jammed, command.getMachineId(), command.getId(), command.getRequestedBy(), now);
            taken = 1;
            compare(command, 1, 1);
        } else if ((operation == MaintenanceOperation.CLOSE_LOWER || operation == MaintenanceOperation.CLOSE_ALL) && command.getRemovedCount() != null
                && command.getRemovedCount() == 0) {
            // Issue #168 (FLOW-4b), #172 (also CLOSE_ALL): 0 on a column with a jammed bowl: the bowl went back into the selling position; without
            // one, only the gates close.
            putBack = putBack(command, slot, now);
            command.setCountMismatch(false);
        } else if (operation.lower() && command.getRemovedCount() != null) {
            // Issue #125: a close without a count only closes the gates.
            taken = takeOut(command, slot, now);
        }
        if (!loads.isEmpty()) {
            var problem = restockLoads.problem(slot, loads, batches);
            if (problem.isPresent()) return new Effect(Result.LOADS_REFUSED, problem.get().message());
            restockLoads.apply(command, slot, loads, batches, now);
        }

        slot.setGates(slot.isLowerOpen() && !operation.lower(), slot.isUpperOpen() && !operation.upper(), now);
        // Issue #168 (FLOW-4a): a bowl left through the lower gate with the upper one closed empties the selling position; closing the upper
        // gate (CLOSE_UPPER, CLOSE_ALL) with both gates closed lets the stack come down onto the lower gate; a bowl put back fills it.
        if (items.countBySlotIdAndStatusIn(slot.getId(), PHYSICAL) == 0) slot.setHeadReady(true);
        else if (taken > 0 && operation == MaintenanceOperation.CLOSE_LOWER) slot.setHeadReady(false);
        else if (putBack) slot.setHeadReady(true);
        else if (operation.upper() && !slot.isLowerOpen() && !slot.isUpperOpen()) slot.setHeadReady(true);
        slots.flush();
        items.flush();
        history.flush();
        announce(before, slot, command);
        // The hand-over and the loads announce their own bowls.
        if (putBack || (taken > 0 && order == null))
            events.publishEvent(DataChangedEvent.of(RealtimeTopic.INVENTORY, slot.getId(), command.getMachineId()));
        return Effect.APPLIED;
    }

    /** Issue #185: what a machine screen shows of a column. */
    private record ColumnState(boolean lowerOpen, boolean upperOpen, boolean headReady) {
        static ColumnState of(MachineSlot slot) {
            return new ColumnState(slot.isLowerOpen(), slot.isUpperOpen(), slot.isHeadReady());
        }
    }

    private void announce(ColumnState before, MachineSlot slot, MaintenanceCommand command) {
        if (!before.equals(ColumnState.of(slot)))
            events.publishEvent(DataChangedEvent.of(RealtimeTopic.MACHINE, command.getMachineId(), command.getMachineId()));
    }

    /** The bowls the person counted, the head first (CLOSE_LOWER: a jammed bowl first); never more than the column holds now. */
    private int takeOut(MaintenanceCommand command, MachineSlot slot, Instant now) {
        int entered = command.getRemovedCount() == null ? 0 : command.getRemovedCount();
        items.findForUpdateBySlotIdAndStatusInOrderById(slot.getId(), REMOVABLE);
        // Locked above; the order of the column is the database's (the head rule), never a comparison of UUIDs in Java.
        List<InventoryItem> bowls = new ArrayList<>(items.findHeadCandidates(slot.getId(), REMOVABLE, Pageable.unpaged()));
        // Issue #172: a CLOSE_ALL that discards a jammed bowl (reason DISPENSE_FAILED) takes it first, as CLOSE_LOWER does.
        if (command.getOperation() == MaintenanceOperation.CLOSE_LOWER || command.getReason() == com.fruitmachine.backend.maintenance.enums.MaintenanceReason.DISPENSE_FAILED) bowls.sort(JAMMED_FIRST);
        int taken = Math.min(entered, bowls.size());
        bowls.subList(0, taken).forEach(bowl -> remove(command, slot, bowl, now));
        command.setRemovedCount(taken);
        compare(command, entered, taken);
        return taken;
    }

    /**
     * The stock is compared with what the person entered; a difference is kept and logged, never blocking. Issue #168 (SENSOR-1): the drop switch
     * count (bowlCount) is kept for reference only, never compared.
     */
    private static void compare(MaintenanceCommand command, int entered, int taken) {
        boolean mismatch = entered != taken;
        command.setCountMismatch(mismatch);
        if (mismatch) log.warn("Maintenance command {} {}: {} bowl(s) entered, {} booked", command.getCommandCode(), command.getOperation(), entered, taken);
    }

    /**
     * Issue #168 (FLOW-4b): the jammed bowl (DISPENSE_FAILED, head first) is AVAILABLE again in the selling position; its order allocation is
     * released (the order stays DISPENSE_FAILED, waiting for its refund) and a RETURN transaction (JAM_CLEARED) is written. false: no jammed bowl.
     */
    private boolean putBack(MaintenanceCommand command, MachineSlot slot, Instant now) {
        Set<InventoryStatus> jammed = EnumSet.of(InventoryStatus.DISPENSE_FAILED);
        items.findForUpdateBySlotIdAndStatusInOrderById(slot.getId(), jammed);
        InventoryItem bowl = items.findHeadCandidates(slot.getId(), jammed, Pageable.unpaged()).stream().findFirst().orElse(null);
        if (bowl == null) return false;
        allocations.releaseLiveOf(bowl.getId(), now);
        bowl.setStatus(InventoryStatus.AVAILABLE);
        bowl.setReservedAt(null);
        var event = new InventoryTransaction();
        event.setInventoryItem(bowl);
        event.setMachineId(slot.getMachineId() != null ? slot.getMachineId() : command.getMachineId());
        event.setSlotId(slot.getId());
        event.setType(InventoryTransactionType.RETURN);
        event.setReferenceId(command.getId());
        event.setPerformedBy(command.getRequestedBy());
        event.setReason(JAM_CLEARED);
        event.setStatusBefore(InventoryStatus.DISPENSE_FAILED);
        event.setStatusAfter(InventoryStatus.AVAILABLE);
        history.save(event);
        log.info("Maintenance command {}: jammed bowl {} of column {} put back for sale", command.getCommandCode(), bowl.getId(), slot.getSlotCode());
        return true;
    }

    /** Issue #116: the jammed bowl of the column that can be handed to this order. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<InventoryItem> jammedBowl(UUID slotId, Order order, boolean lock) {
        Set<InventoryStatus> jammed = EnumSet.of(InventoryStatus.DISPENSE_FAILED);
        var bowls = lock ? items.findForUpdateBySlotIdAndStatusInOrderById(slotId, jammed) : items.findHeadCandidates(slotId, jammed, Pageable.unpaged());
        return bowls.stream().filter(bowl -> handOver.allowed(order, bowl)).findFirst();
    }

    private MachineSlot lockSlot(MaintenanceCommand command) {
        return slots.findForUpdateByIdAndMachineId(command.getSlotId(), command.getMachineId()).orElseThrow();
    }

    private void remove(MaintenanceCommand command, MachineSlot slot, InventoryItem bowl, Instant now) {
        InventoryStatus before = bowl.getStatus();
        bowl.setStatus(InventoryStatus.REMOVED);
        bowl.setRemovedAt(bowl.getLoadedAt() != null && now.isBefore(bowl.getLoadedAt()) ? bowl.getLoadedAt() : now);
        var event = new InventoryTransaction();
        event.setInventoryItem(bowl);
        event.setMachineId(slot.getMachineId() != null ? slot.getMachineId() : command.getMachineId());
        event.setSlotId(slot.getId());
        event.setType(InventoryTransactionType.REMOVE);
        event.setReferenceId(command.getId());
        event.setPerformedBy(command.getRequestedBy());
        event.setReason(historyReason(command));
        event.setStatusBefore(before);
        event.setStatusAfter(InventoryStatus.REMOVED);
        history.save(event);
        // Issue #197: the order of a jammed bowl no longer holds it.
        allocations.removeLiveOf(bowl.getId(), bowl.getRemovedAt());
    }

    /** e.g. "CLOSE_ALL DAMAGED: lid cracked"; at most 500 characters. */
    static String historyReason(MaintenanceCommand command) {
        String text = command.getOperation().name() + " " + command.getReason().name() + (command.getNote() == null ? "" : ": " + command.getNote());
        return text.length() > 500 ? text.substring(0, 500) : text;
    }
}
