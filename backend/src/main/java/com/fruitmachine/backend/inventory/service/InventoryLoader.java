package com.fruitmachine.backend.inventory.service;

import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import java.util.Optional;
import com.fruitmachine.backend.common.error.ErrorCode;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.inventory.entity.InventoryItem;
import com.fruitmachine.backend.inventory.entity.InventoryTransaction;
import com.fruitmachine.backend.inventory.enums.InventoryStatus;
import com.fruitmachine.backend.inventory.enums.InventoryTransactionType;
import com.fruitmachine.backend.inventory.repository.InventoryItemRepository;
import com.fruitmachine.backend.inventory.repository.InventoryTransactionRepository;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.product.entity.ProductBatch;
import com.fruitmachine.backend.user.entity.User;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The loading core shared by direct loading (InventoryService) and restock work orders (#68). The caller already holds the locks
 * in the global loading order Product -> Batch -> Machine -> Slot and checked its own status rules; this checks that the slot holds
 * no bowl of another product (DF-04), capacity and the batch's declared quantity, then creates the bowls (AVAILABLE) with one LOAD
 * history row each.
 */
@Component
@RequiredArgsConstructor
public class InventoryLoader {
    public static final Set<InventoryStatus> PHYSICAL = EnumSet.of(InventoryStatus.AVAILABLE, InventoryStatus.RESERVED, InventoryStatus.EXPIRED,
            InventoryStatus.DISPENSE_FAILED);
    public static final String BATCH_SALE_BLOCKED = "BATCH_SALE_BLOCKED";
    public static final String SLOT_CAPACITY_EXCEEDED = "SLOT_CAPACITY_EXCEEDED";
    public static final String BATCH_QUANTITY_EXCEEDED = "BATCH_QUANTITY_EXCEEDED";
    /** DF-04: a slot holds bowls of one product (Report 3); bowls of another product must be removed (or sold) first. */
    public static final String SLOT_HOLDS_ANOTHER_PRODUCT = "SLOT_HOLDS_ANOTHER_PRODUCT";

    private final InventoryItemRepository items;
    private final InventoryTransactionRepository history;
    private final org.springframework.context.ApplicationEventPublisher events;

    /** Why a column cannot take bowls: the code, the numbers and names of the sentence (issue #147), and the sentence itself, code first. */
    public record Problem(ErrorCode code, Map<String, ?> params, String message) {
        public ConflictException exception() {
            return new ConflictException(code, params, message);
        }
    }

    /** DF-04, issue #193: the one rule of loading and planning: every bowl physically in the slot is of the product. Empty when it is. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Problem> otherProduct(MachineSlot slot, UUID productId) {
        var others = items.findOtherProductNamesInSlot(slot.getId(), productId, PHYSICAL);
        if (others.isEmpty()) return Optional.empty();
        return Optional.of(new Problem(ErrorCode.SLOT_HOLDS_ANOTHER_PRODUCT, Map.of("slotCode", slot.getSlotCode(), "products", others),
                SLOT_HOLDS_ANOTHER_PRODUCT + ": slot " + slot.getSlotCode() + " still holds bowls of " + String.join(", ", others)
                        + "; a slot holds one product, remove those bowls first"));
    }

    /**
     * Why the slot cannot take the bowls; empty when it can. Issue #114: the block takes the batch row lock too, so under it this is final.
     *
     * @param intoSlot  bowls for the slot, earlier loads of the same command included
     * @param fromBatch of which from this batch
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Problem> problem(ProductBatch batch, MachineSlot slot, int intoSlot, int fromBatch) {
        if (batch.isSaleBlocked())
            return Optional.of(new Problem(ErrorCode.BATCH_SALE_BLOCKED, Map.of(), BATCH_SALE_BLOCKED + ": batch " + batch.getBatchCode() + " is off sale; load another batch"));
        var other = otherProduct(slot, batch.getProduct().getId());
        if (other.isPresent()) return other;
        long physical = items.countBySlotIdAndStatusIn(slot.getId(), PHYSICAL);
        if (physical + intoSlot > slot.getCapacity())
            return Optional.of(new Problem(ErrorCode.SLOT_CAPACITY_EXCEEDED, Map.of("capacity", slot.getCapacity(), "physical", physical, "requested", intoSlot),
                    SLOT_CAPACITY_EXCEEDED + ": Slot capacity exceeded"));
        long used = items.countByBatchId(batch.getId());
        if (used + fromBatch > batch.getQuantity())
            return Optional.of(new Problem(ErrorCode.BATCH_QUANTITY_EXCEEDED, Map.of("remaining", Math.max(0, batch.getQuantity() - used)),
                    BATCH_QUANTITY_EXCEEDED + ": Batch declared quantity exceeded"));
        return Optional.empty();
    }

    /**
     * @param strictOrder give each bowl its own loaded_at (now + i microseconds), so the column's FIFO order is the loading order and
     *                    never a UUID tie-break
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<InventoryItem> load(ProductBatch batch, MachineSlot slot, UUID machineId, int quantity, User actor, UUID referenceId, String reason,
            Instant now, boolean strictOrder) {
        problem(batch, slot, quantity, quantity).ifPresent(p -> { throw p.exception(); });
        var loaded = new ArrayList<InventoryItem>();
        for (int n = 0; n < quantity; n++) {
            var item = new InventoryItem();
            item.setBatch(batch);
            item.setSlot(slot);
            item.setStatus(InventoryStatus.AVAILABLE);
            item.setLoadedAt(strictOrder ? now.plusNanos(1000L * n) : now);
            loaded.add(item);
        }
        items.saveAllAndFlush(loaded);
        for (var item : loaded) {
            var event = new InventoryTransaction();
            event.setInventoryItem(item);
            event.setMachineId(machineId);
            event.setSlotId(slot.getId());
            event.setType(InventoryTransactionType.LOAD);
            event.setReferenceId(referenceId);
            event.setPerformedBy(actor);
            event.setReason(reason);
            event.setStatusAfter(InventoryStatus.AVAILABLE);
            history.save(event);
        }
        history.flush();
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.INVENTORY, slot.getId(), machineId));
        return loaded;
    }
}
