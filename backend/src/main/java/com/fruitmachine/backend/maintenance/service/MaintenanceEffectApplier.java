package com.fruitmachine.backend.maintenance.service;

import com.fruitmachine.backend.maintenance.entity.MaintenanceCommandLoad;
import com.fruitmachine.backend.maintenance.enums.MaintenanceOperation;
import com.fruitmachine.backend.maintenance.repository.MaintenanceCommandLoadRepository;
import com.fruitmachine.backend.maintenance.repository.MaintenanceCommandRepository;
import com.fruitmachine.backend.product.entity.ProductBatch;
import com.fruitmachine.backend.restock.service.RestockLoads;
import com.fruitmachine.backend.workorder.task.service.TaskProgress;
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
        if (command.getOperation() == MaintenanceOperation.FEED_ONE) {
            slot.setHeadReady(true);
        } else {
            var closed = commands.findClosesAfter(command.getId(), CLOSES);
            boolean lower = command.getOperation().lower() && closed.stream().noneMatch(MaintenanceOperation::lower);
            boolean upper = command.getOperation().upper() && closed.stream().noneMatch(MaintenanceOperation::upper);
            slot.setGates(slot.isLowerOpen() || lower, slot.isUpperOpen() || upper, now);
        }
        slots.flush();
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

        int taken = 0;
        if (order != null) {
            InventoryItem jammed = jammedBowl(slot.getId(), order, true).orElse(null);
            if (jammed == null) return new Effect(Result.HAND_OVER_REFUSED, ManualDeliveryService.HAND_OVER_NOT_ALLOWED);
            handOver.deliver(order, jammed, command.getMachineId(), command.getId(), command.getRequestedBy(), now);
            taken = 1;
            compare(command, 1, 1);
        } else if (operation.lower() && command.getRemovedCount() != null) {
            // Issue #125: a close without a count only closes the gates.
            taken = takeOut(command, slot, now);
        }
        if (!loads.isEmpty()) {
            var problem = restockLoads.problem(slot, loads, batches);
            if (problem.isPresent()) return new Effect(Result.LOADS_REFUSED, problem.get());
            restockLoads.apply(command, slot, loads, batches, now);
        }

        slot.setGates(slot.isLowerOpen() && !operation.lower(), slot.isUpperOpen() && !operation.upper(), now);
        if (items.countBySlotIdAndStatusIn(slot.getId(), PHYSICAL) == 0) slot.setHeadReady(true);
        else if (taken > 0) slot.setHeadReady(false);
        else if (operation == MaintenanceOperation.CLOSE_UPPER && !slot.isLowerOpen()) slot.setHeadReady(true);
        slots.flush();
        items.flush();
        history.flush();
        return Effect.APPLIED;
    }

    /** The bowls the person counted, the head first (CLOSE_LOWER: a jammed bowl first); never more than the column holds now. */
    private int takeOut(MaintenanceCommand command, MachineSlot slot, Instant now) {
        int entered = command.getRemovedCount() == null ? 0 : command.getRemovedCount();
        items.findForUpdateBySlotIdAndStatusInOrderById(slot.getId(), REMOVABLE);
        // Locked above; the order of the column is the database's (the head rule), never a comparison of UUIDs in Java.
        List<InventoryItem> bowls = new ArrayList<>(items.findHeadCandidates(slot.getId(), REMOVABLE, Pageable.unpaged()));
        if (command.getOperation() == MaintenanceOperation.CLOSE_LOWER) bowls.sort(JAMMED_FIRST);
        int taken = Math.min(entered, bowls.size());
        bowls.subList(0, taken).forEach(bowl -> remove(command, slot, bowl, now));
        command.setRemovedCount(taken);
        compare(command, entered, taken);
        return taken;
    }

    /** The sensor and the stock are compared with what the person entered; a difference is kept and logged, never blocking. */
    private static void compare(MaintenanceCommand command, int entered, int taken) {
        boolean mismatch = entered != taken || (command.getBowlCount() != null && command.getBowlCount() != entered);
        command.setCountMismatch(mismatch);
        if (mismatch) log.warn("Maintenance command {} {}: {} bowl(s) entered, {} booked, sensor counted {}", command.getCommandCode(), command.getOperation(),
                entered, taken, command.getBowlCount());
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
    }

    /** e.g. "CLOSE_ALL DAMAGED: lid cracked"; at most 500 characters. */
    static String historyReason(MaintenanceCommand command) {
        String text = command.getOperation().name() + " " + command.getReason().name() + (command.getNote() == null ? "" : ": " + command.getNote());
        return text.length() > 500 ? text.substring(0, 500) : text;
    }
}
