package com.fruitmachine.backend.inventory.service;

import com.fruitmachine.backend.pricing.model.NearExpiryWindow;
import com.fruitmachine.backend.pricing.service.PricingService;
import com.fruitmachine.backend.pricing.service.PricingSettingsService;
import com.fruitmachine.backend.common.exception.*;
import com.fruitmachine.backend.inventory.dto.*;
import com.fruitmachine.backend.inventory.entity.*;
import com.fruitmachine.backend.inventory.enums.*;
import com.fruitmachine.backend.inventory.mapper.InventoryMapper;
import com.fruitmachine.backend.inventory.repository.*;
import com.fruitmachine.backend.machine.enums.*;
import com.fruitmachine.backend.machine.repository.*;
import com.fruitmachine.backend.product.batch.repository.ProductBatchRepository;
import com.fruitmachine.backend.product.enums.ProductStatus;
import com.fruitmachine.backend.product.repository.ProductRepository;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.security.user.AuthenticatedUser;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.user.repository.UserRepository;
import jakarta.validation.Valid;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.domain.Specification;
import com.fruitmachine.backend.security.permission.Permissions;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

@Service @RequiredArgsConstructor @Validated
public class InventoryService {
    private static final Set<InventoryStatus> PHYSICAL = Set.of(InventoryStatus.AVAILABLE, InventoryStatus.RESERVED, InventoryStatus.EXPIRED, InventoryStatus.DISPENSE_FAILED);
    private final InventoryItemRepository items;
    private final InventoryTransactionRepository history;
    private final ProductBatchRepository batches;
    private final ProductRepository products;
    private final MachineRepository machines;
    private final MachineSlotRepository slots;
    private final UserRepository users;
    private final InventoryMapper mapper;
    private final InventoryLoader loader;
    private final com.fruitmachine.backend.workorder.service.ColumnOperationGuard columnGuard;
    private final com.fruitmachine.backend.workorder.task.service.TaskScope taskScope;
    private final com.fruitmachine.backend.workorder.task.service.TaskProgress taskProgress;
    private final com.fruitmachine.backend.order.service.ManualDeliveryService handOver;
    private final com.fruitmachine.backend.order.repository.OrderItemAllocationRepository allocations;
    private final PricingService pricing;
    private final PricingSettingsService pricingSettings;
    private final Clock clock;
    /** Issue #136 (X4): Staff reads the stock of the machines of their open work orders only. */
    private final com.fruitmachine.backend.workorder.service.MachineScope scope;
    private final org.springframework.context.ApplicationEventPublisher events;

    @Transactional
    // Issue #68: direct loading (outside a restock work order) is ADMIN only.
    @PreAuthorize(Permissions.HAS_INVENTORY_LOAD_DIRECT)
    public InventoryLoadResponse loadInventory(@Valid LoadInventoryRequest request) {
        // Scalar lookup avoids managed stale snapshots before acquiring locks.
        UUID productId = batches.findProductIdById(request.batchId()).orElseThrow(() -> missing("Product batch"));
        UUID machineId = slots.findMachineIdById(request.slotId()).orElseThrow(() -> missing("Machine slot"));
        // One global order for loading: Product -> Batch -> Machine -> Slot -> new Items.
        var product = products.findForUpdateById(productId).orElseThrow(() -> missing("Product"));
        var batch = batches.findForUpdateById(request.batchId()).orElseThrow(() -> missing("Product batch"));
        var machine = machines.findForUpdateById(machineId).orElseThrow(() -> missing("Machine"));
        var slot = slots.findForUpdateById(request.slotId()).orElseThrow(() -> missing("Machine slot"));
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        // Issue #147: codes for the frontend's sentences.
        if (product.getStatus() != ProductStatus.ACTIVE) throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.PRODUCT_INACTIVE, Map.of(), "Product must be ACTIVE");
        if (!batch.getExpiresAt().isAfter(now))
            throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.BATCH_EXPIRED, Map.of("expiresAt", batch.getExpiresAt().toString()), "Batch is expired");
        if (machine.getStatus() == MachineStatus.INACTIVE)
            throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.MACHINE_INACTIVE, Map.of(), "Machine must be ACTIVE or MAINTENANCE for loading");
        if (slot.getStatus() != SlotStatus.ACTIVE) throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.SLOT_INACTIVE, Map.of(), "Slot must be ACTIVE for loading");
        User actor = actor(); UUID operation = UUID.randomUUID();
        var loaded = loader.load(batch, slot, machineId, request.quantity(), actor, operation, null, now, false);
        var window = discountWindow(now);
        return new InventoryLoadResponse(operation, loaded.size(), loaded.stream().map(item -> mapper.item(item, now, window)).toList());
    }
    /** Issue #89: a bowl stuck after a failed dispense may also be taken out by hand. */
    static final java.util.Set<InventoryStatus> MANUALLY_REMOVABLE = java.util.EnumSet.of(InventoryStatus.AVAILABLE, InventoryStatus.EXPIRED, InventoryStatus.DISPENSE_FAILED);

    @Transactional
    @PreAuthorize(Permissions.HAS_INVENTORY_REMOVE_EXECUTE)
    public InventoryItemResponse removeInventoryItem(UUID id, @Valid RemoveInventoryRequest request) {
        UUID slotId = items.findSlotIdById(id);
        // Issue #116: the order before the slot, as refunds and the dispense results take it first.
        var order = request.handedToCustomer() == null ? null : handOver.lock(request.handedToCustomer().orderId());
        // Removal only takes Slot -> Item locks; it cannot form a cycle with loading.
        if (slotId != null) slots.findForUpdateById(slotId).orElseThrow(() -> missing("Machine slot"));
        var item = items.findForUpdateById(id).orElseThrow(() -> missing("Inventory item"));
        User actor = actor();
        var slot = item.getSlot();
        UUID machineId = slot == null ? null : slot.getMachine().getId();
        // Issue #89, #104: assignee or manager, under an IN_PROGRESS work order of the bowl's machine; the work order is the history reference.
        var workOrder = columnGuard.require(request.workOrderId(), machineId, actor.getId());
        InventoryStatus before = item.getStatus();
        if (!MANUALLY_REMOVABLE.contains(before))
            throw new ConflictException("Only AVAILABLE, EXPIRED or DISPENSE_FAILED items may be removed by hand (item is " + before + ")");
        // Issue #93: the removal belongs to a task of the work order on this slot, which gives the reason; the task is the reference.
        // Work orders started before tasks existed keep the V30 rule (free reason, the work order as reference).
        UUID reference;
        String reason;
        UUID task = null;
        if (workOrder.isLegacyColumnScope()) {
            if (request.taskId() != null) throw new BadRequestException("taskId is not used by a work order started before tasks existed");
            if (request.reason() == null) throw new BadRequestException("reason is required");
            reference = workOrder.getId();
            reason = request.reason();
        } else {
            var used = taskScope.forManualRemoval(workOrder, slot, item, request.taskId(), clock.instant());
            if (request.handedToCustomer() != null && used.getType() != com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType.REMOVE_JAMMED)
                throw com.fruitmachine.backend.order.service.ManualDeliveryService.notAllowed("a bowl is handed over for a REMOVE_JAMMED task, not " + used.getType());
            var why = request.reason() == null ? com.fruitmachine.backend.workorder.task.service.TaskScope.defaultReason(workOrder, used) : maintenanceReason(request.reason());
            com.fruitmachine.backend.workorder.task.service.TaskScope.requireNote(why, request.note());
            task = used.getId();
            reference = task;
            reason = why.name() + (request.note() == null ? "" : ": " + request.note());
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (order != null) {
            if (!item.getBatch().getExpiresAt().isAfter(now)) throw com.fruitmachine.backend.order.service.ManualDeliveryService.notAllowed("the bowl has expired");
            handOver.requireAllowed(order, item);
            handOver.deliver(order.get(), item, machineId, reference, actor, now);
        } else {
            item.setStatus(InventoryStatus.REMOVED); item.setRemovedAt(now);
            append(item, machineId, slotId, InventoryTransactionType.REMOVE,
                    reference, actor, reason.length() > 500 ? reason.substring(0, 500) : reason, before, InventoryStatus.REMOVED);
            allocations.removeLiveOf(id, now);
        }
        items.flush(); history.flush();
        // Issue #118: an empty column has nothing to move into the selling position.
        if (slot != null && items.countBySlotIdAndStatusIn(slotId, InventoryLoader.PHYSICAL) == 0 && !slot.isHeadReady()) {
            slot.setHeadReady(true);
            events.publishEvent(DataChangedEvent.of(RealtimeTopic.MACHINE, machineId, machineId));
        }
        // Issue #185: a hand-over announces its bowl itself.
        if (order == null) events.publishEvent(DataChangedEvent.of(RealtimeTopic.INVENTORY, slotId, machineId));
        if (task != null) taskProgress.removed(task, 1);
        taskProgress.slotChanged(slotId, now);
        return mapper.item(item, now, discountWindow(now));
    }
    private static com.fruitmachine.backend.maintenance.enums.MaintenanceReason maintenanceReason(String reason) {
        try {
            return com.fruitmachine.backend.maintenance.enums.MaintenanceReason.valueOf(reason);
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("reason must be one of " + java.util.Arrays.toString(com.fruitmachine.backend.maintenance.enums.MaintenanceReason.values()));
        }
    }
    private User actor() {
        var principal = (AuthenticatedUser) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        return users.findById(principal.getId()).orElseThrow(() -> missing("Actor"));
    }
    /** Issue #61: the near-expiry window with the current setting, read once per request. */
    private NearExpiryWindow discountWindow(Instant now) {
        return pricing.window(now, pricingSettings.current());
    }
    private void append(InventoryItem item, UUID machineId, UUID slotId, InventoryTransactionType type, UUID reference,
            User actor, String reason, InventoryStatus before, InventoryStatus after) {
        var event = new InventoryTransaction(); event.setInventoryItem(item); event.setMachineId(machineId); event.setSlotId(slotId);
        event.setType(type); event.setReferenceId(reference); event.setPerformedBy(actor);
        event.setReason(reason); event.setStatusBefore(before); event.setStatusAfter(after); history.save(event);
    }
    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    public InventoryItemResponse getInventoryItem(UUID id) {
        Instant now = clock.instant();
        var item = items.findById(id).orElseThrow(() -> missing("Inventory item"));
        if (!scope.allows(item.getSlot() == null ? null : item.getSlot().getMachine().getId())) throw missing("Inventory item");
        return mapper.item(item, now, discountWindow(now));
    }
    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    public InventoryPageResponse listInventory(int page, int size, UUID machineId, UUID slotId, UUID batchId, InventoryStatus status, Boolean expired, String sort) {
        Instant now = clock.instant();
        // Paging and sort are validated first, also for a caller whose scope is empty.
        var pageable = page(page, size, sort, Set.of("id", "status", "loadedAt", "createdAt", "updatedAt"));
        if (machineId != null) scope.require(machineId);
        var inScope = machineId == null ? scope.current().orElse(null) : null;
        if (inScope != null && inScope.isEmpty()) return new InventoryPageResponse(List.of(), page, size, 0, 0);
        Specification<InventoryItem> filter = (root, query, cb) -> {
            var predicates = new ArrayList<jakarta.persistence.criteria.Predicate>();
            if (machineId != null) predicates.add(cb.equal(root.get("slot").get("machine").get("id"), machineId));
            if (inScope != null) predicates.add(root.get("slot").get("machine").get("id").in(inScope));
            if (slotId != null) predicates.add(cb.equal(root.get("slotId"), slotId));
            if (batchId != null) predicates.add(cb.equal(root.get("batch").get("id"), batchId));
            if (status != null) predicates.add(cb.equal(root.get("status"), status));
            if (expired != null) predicates.add(expired ? cb.lessThanOrEqualTo(root.get("batch").get("expiresAt"), now) : cb.greaterThan(root.get("batch").get("expiresAt"), now));
            return cb.and(predicates.toArray(jakarta.persistence.criteria.Predicate[]::new));
        };
        var result = items.findAll(filter, pageable);
        var window = discountWindow(now);
        return new InventoryPageResponse(result.getContent().stream().map(item -> mapper.item(item, now, window)).toList(), page, size, result.getTotalElements(), result.getTotalPages());
    }
    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    public InventoryPageResponse getMachineInventory(UUID machineId, int page, int size, InventoryStatus status, Boolean expired) {
        scope.require(machineId);
        if (!machines.existsById(machineId)) throw missing("Machine");
        return listInventory(page, size, machineId, null, null, status, expired, null);
    }
    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    public InventoryPageResponse getSlotInventory(UUID machineId, UUID slotId, int page, int size, InventoryStatus status, Boolean expired) {
        requireSlot(machineId, slotId);
        return listInventory(page, size, machineId, slotId, null, status, expired, null);
    }
    /** REPEATABLE READ so the counts and the head come from one snapshot. */
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    public InventorySummaryResponse getInventorySummary(UUID machineId, UUID slotId) {
        requireSlot(machineId, slotId); Instant now = clock.instant();
        var head = items.findHeadCandidates(slotId, PHYSICAL, PageRequest.of(0, 1)).stream().findFirst().orElse(null);
        var counts = items.counts(slotId, now, PHYSICAL, InventoryStatus.AVAILABLE, InventoryStatus.EXPIRED, InventoryStatus.RESERVED, ProductStatus.ACTIVE);
        // Capacity, eligibility and item counts share one database statement snapshot.
        boolean eligible = counts.getSlotStatus() == SlotStatus.ACTIVE && counts.getMachineStatus() == MachineStatus.ACTIVE;
        return new InventorySummaryResponse(machineId, slotId, counts.getCapacity(), counts.getOccupied(), counts.getAvailable(), counts.getExpired(), counts.getReserved(),
                eligible ? counts.getActiveProductAvailable() : 0, Math.max(0L, counts.getCapacity() - counts.getOccupied()), now,
                head == null ? null : head.getStatus(),
                head != null && (head.getStatus() == InventoryStatus.EXPIRED || !head.getBatch().getExpiresAt().isAfter(now)));
    }
    private com.fruitmachine.backend.machine.entity.MachineSlot requireSlot(UUID machineId, UUID slotId) {
        scope.require(machineId);
        if (!machines.existsById(machineId)) throw missing("Machine");
        return slots.findByIdAndMachineId(slotId, machineId).orElseThrow(() -> missing("Slot in specified machine"));
    }
    static final Set<InventoryTransactionType> STOCK_MOVEMENTS = java.util.EnumSet.of(InventoryTransactionType.LOAD, InventoryTransactionType.SALE,
            InventoryTransactionType.EXPIRE, InventoryTransactionType.REMOVE, InventoryTransactionType.ADJUSTMENT);
    /** Issue #197 (HIST-1): the only RETURN people see: a jammed bowl put back for sale. */
    private static final String PUT_BACK = com.fruitmachine.backend.maintenance.service.MaintenanceEffectApplier.JAM_CLEARED;
    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    public InventoryTransactionPageResponse listInventoryTransactions(int page, int size, UUID itemId, UUID machineId, UUID slotId, UUID referenceId, InventoryTransactionType type) {
        // Issue #124: stock movements only; reservations and the returns of cancelled or expired orders stay written but are not history for people.
        if (type != null && type != InventoryTransactionType.RETURN && !STOCK_MOVEMENTS.contains(type))
            throw new BadRequestException("type must be a stock movement", Map.of("type", "LOAD, SALE, EXPIRE, REMOVE, ADJUSTMENT or RETURN"));
        var pageable = page(page, size, null, Set.of("createdAt"));
        if (machineId != null) scope.require(machineId);
        var inScope = machineId == null ? scope.current().orElse(null) : null;
        if (inScope != null && inScope.isEmpty()) return new InventoryTransactionPageResponse(List.of(), page, size, 0, 0);
        Specification<InventoryTransaction> filter = (root, query, cb) -> {
            var predicates = new ArrayList<jakarta.persistence.criteria.Predicate>();
            predicates.add(cb.or(root.get("type").in(STOCK_MOVEMENTS),
                    cb.and(cb.equal(root.get("type"), InventoryTransactionType.RETURN), cb.equal(root.get("reason"), PUT_BACK))));
            if (inScope != null) predicates.add(root.get("machineId").in(inScope));
            if (itemId != null) predicates.add(cb.equal(root.get("inventoryItem").get("id"), itemId));
            if (machineId != null) predicates.add(cb.equal(root.get("machineId"), machineId));
            if (slotId != null) predicates.add(cb.equal(root.get("slotId"), slotId));
            if (referenceId != null) predicates.add(cb.equal(root.get("referenceId"), referenceId));
            if (type != null) predicates.add(cb.equal(root.get("type"), type));
            return cb.and(predicates.toArray(jakarta.persistence.criteria.Predicate[]::new));
        };
        var result = history.findAll(filter, pageable);
        return new InventoryTransactionPageResponse(result.getContent().stream().map(mapper::transaction).toList(), page, size, result.getTotalElements(), result.getTotalPages());
    }
    private PageRequest page(int page, int size, String input, Set<String> fields) {
        if (page < 0 || size < 1 || size > 100) throw new BadRequestException("Page must be nonnegative and size between 1 and 100");
        String[] parts = (input == null ? "createdAt,desc" : input).split(",", -1);
        if (parts.length > 2 || !fields.contains(parts[0]) || (parts.length == 2 && !Set.of("asc", "desc").contains(parts[1].toLowerCase(Locale.ROOT)))) throw new BadRequestException("Invalid inventory sort");
        Sort sort = Sort.by(parts.length == 2 && parts[1].equalsIgnoreCase("desc") ? Sort.Direction.DESC : Sort.Direction.ASC, parts[0]);
        return PageRequest.of(page, size, parts[0].equals("id") ? sort : sort.and(Sort.by("id")));
    }
    private ResourceNotFoundException missing(String name) { return new ResourceNotFoundException(name + " not found"); }
}
