package com.fruitmachine.backend.restock.service;

import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.machine.enums.SlotStatus;
import com.fruitmachine.backend.machine.repository.MachineRepository;
import com.fruitmachine.backend.machine.repository.MachineSlotRepository;
import com.fruitmachine.backend.product.entity.Product;
import com.fruitmachine.backend.product.enums.ProductStatus;
import com.fruitmachine.backend.product.repository.ProductRepository;
import com.fruitmachine.backend.restock.dto.CreateRestockWorkOrderRequest;
import com.fruitmachine.backend.restock.dto.RestockLineResponse;
import com.fruitmachine.backend.restock.dto.RestockSuggestionResponse;
import com.fruitmachine.backend.restock.dto.UpdateRestockLineRequest;
import com.fruitmachine.backend.restock.entity.RestockLine;
import com.fruitmachine.backend.restock.repository.RestockLineRepository;
import com.fruitmachine.backend.restock.repository.RestockQueries;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.workorder.dto.CreateWorkOrderRequest;
import com.fruitmachine.backend.workorder.dto.RestockLineInput;
import com.fruitmachine.backend.workorder.dto.WorkOrderResponse;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.enums.WorkOrderType;
import com.fruitmachine.backend.workorder.service.WorkOrderCreationExtension;
import com.fruitmachine.backend.workorder.service.WorkOrderService;
import com.fruitmachine.backend.workorder.service.WorkOrderStartCheck;
import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/** Planning of RESTOCK work orders (issue #68 §3): lines on create, from suggestions, and line edits while nothing is loaded. */
@Service
@Validated
@RequiredArgsConstructor
public class RestockPlanningService implements WorkOrderCreationExtension, WorkOrderStartCheck {
    public static final String RESTOCK_WITHOUT_LINES = "RESTOCK_WITHOUT_LINES";
    public static final String LINE_ALREADY_LOADED = "LINE_ALREADY_LOADED";
    public static final String DUPLICATE_LINE = "DUPLICATE_LINE";
    /** Issue #193: a column takes one product per work order, also after it was emptied. */
    public static final String SLOT_PLANNED_FOR_ANOTHER_PRODUCT = "SLOT_PLANNED_FOR_ANOTHER_PRODUCT";
    public static final String SLOT_INACTIVE = "SLOT_INACTIVE";
    public static final String PRODUCT_INACTIVE = "PRODUCT_INACTIVE";
    public static final String NOTHING_TO_RESTOCK = "NOTHING_TO_RESTOCK";
    /** Issue #146: the planned bowls do not fit next to the bowls that stay in the column. */
    public static final String EXCEEDS_FREE_SPACE = "EXCEEDS_FREE_SPACE";

    private final RestockLineRepository lines;
    private final RestockQueries queries;
    private final RestockSuggestionService suggestions;
    private final RestockViewService views;
    private final WorkOrderService workOrders;
    private final MachineRepository machines;
    private final MachineSlotRepository slots;
    private final ProductRepository products;
    private final com.fruitmachine.backend.product.batch.repository.ProductBatchRepository batches;
    private final java.time.Clock clock;
    private final com.fruitmachine.backend.config.properties.OrderProperties orders;
    private final jakarta.persistence.EntityManager entityManager;
    private final RestockRemovalPlanner removals;
    private final com.fruitmachine.backend.inventory.repository.InventoryItemRepository items;
    private final com.fruitmachine.backend.inventory.service.InventoryLoader loader;
    private final com.fruitmachine.backend.audit.service.AuditWriter auditWriter;
    private final com.fruitmachine.backend.workorder.service.WorkOrderChanges changes;

    // ---- work order hooks ----

    @Override
    public void afterCreate(WorkOrder order, CreateWorkOrderRequest request) {
        if (request.restockLines() == null || request.restockLines().isEmpty()) return;
        if (!has(Permissions.RESTOCK_PLAN)) throw new AccessDeniedException("Restock lines need RESTOCK_PLAN");
        // Issue #130: a removal task sent with the request is added by the task feature (in either order), so it counts as present.
        Set<UUID> sent = slotsOfTasks(request, RestockRemovalPlanner.REMOVAL);
        Set<UUID> sentEmptying = slotsOfTasks(request, Set.of(com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType.EMPTY_COLUMN));
        Set<UUID> toEmpty = removals.toEmpty(order.getMachineId());
        for (RestockLineInput input : request.restockLines()) add(order, input, toEmpty, sent, sentEmptying);
    }

    private static Set<UUID> slotsOfTasks(CreateWorkOrderRequest request, Set<com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType> types) {
        return request.tasks() == null ? Set.of() : request.tasks().stream().filter(t -> types.contains(t.type()))
                .map(com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskInput::slotId).collect(Collectors.toSet());
    }

    @Override
    public boolean supports(WorkOrderType type) {
        return type == WorkOrderType.RESTOCK;
    }

    /** Check-in: lines are planned; issue #130: every column with a line that must be emptied (bowls may have expired since planning) gets its task. */
    @Override
    public void check(WorkOrder order) {
        if (!lines.existsByWorkOrderId(order.getId())) throw conflict(RESTOCK_WITHOUT_LINES, "plan at least one restock line before starting");
        Set<UUID> toEmpty = removals.toEmpty(order.getMachineId());
        lines.findDetailsByWorkOrderId(order.getId()).stream().map(RestockLine::getSlotId).distinct()
                .forEach(slotId -> removals.ensure(order, slotId, toEmpty, false));
    }

    // ---- planning API ----

    @Transactional
    @PreAuthorize(Permissions.HAS_RESTOCK_PLAN)
    public WorkOrderResponse createFromSuggestions(UUID machineId, @Valid CreateRestockWorkOrderRequest request) {
        var machine = machines.findById(machineId).orElseThrow(() -> new ResourceNotFoundException("Machine not found"));
        RestockSuggestionResponse suggested = suggestions.compute(machineId);
        List<RestockLineInput> planned = new ArrayList<>();
        List<UUID> slotIds = new ArrayList<>();
        List<com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskInput> tasks = new ArrayList<>();
        for (var slot : suggested.slots()) {
            // Issue #164 (RUN-12): the rule of GET restock-suggestions: the suggested product, also for an empty column.
            if (slot.suggestedAction() == RestockSuggestionResponse.Action.NONE || slot.suggestedProduct() == null || slot.suggestedLoadQuantity() <= 0) continue;
            // Issue #93: a column to empty before loading gets its EMPTY_COLUMN task (issue #125).
            if (slot.suggestedAction() == RestockSuggestionResponse.Action.EMPTY_THEN_LOAD)
                tasks.add(new com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskInput(slot.slotId(),
                        com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType.EMPTY_COLUMN, null, null));
            planned.add(new RestockLineInput(slot.slotId(), slot.suggestedProduct().id(), slot.suggestedLoadQuantity(), null));
            slotIds.add(slot.slotId());
        }
        if (planned.isEmpty()) throw conflict(NOTHING_TO_RESTOCK, "no slot of this machine needs restocking (or no product is known for it)");
        String title = request.title() == null || request.title().isBlank() ? "Nạp hàng máy " + machine.getCode() : request.title().strip();
        WorkOrderResponse created = workOrders.create(new CreateWorkOrderRequest(WorkOrderType.RESTOCK, machineId, title, null, request.priority(),
                request.assigneeId(), request.dueAt(), planned, tasks, null));
        workOrders.linkAlertsQuietly(created.id(), queries.openStockAlerts(machineId, slotIds));
        return workOrders.get(created.id());
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_RESTOCK_PLAN)
    public RestockLineResponse addLine(UUID workOrderId, @Valid RestockLineInput input) {
        WorkOrder order = workOrders.lockForPlanning(workOrderId);
        requireRestock(order);
        RestockLine line = add(order, input, removals.toEmpty(order.getMachineId()), Set.of(), Set.of());
        changes.changed(order);
        return views.line(line.getId());
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_RESTOCK_PLAN)
    public RestockLineResponse updateLine(UUID workOrderId, UUID lineId, @Valid UpdateRestockLineRequest request) {
        WorkOrder order = workOrders.lockForPlanning(workOrderId);
        requireRestock(order);
        RestockLine line = lockLine(order, lineId);
        if (line.getLoadedQuantity() > 0) throw conflict(LINE_ALREADY_LOADED, "bowls were loaded against this line; plan the difference as a variance");
        MachineSlot slot = slots.findById(line.getSlotId()).orElseThrow();
        var before = snapshot(line, slot.getSlotCode());
        boolean otherProduct = request.productId() != null && !request.productId().equals(line.getProductId());
        if (otherProduct) {
            activeProduct(request.productId());
            if (lines.existsByWorkOrderIdAndSlotIdAndProductId(order.getId(), line.getSlotId(), request.productId()))
                throw conflict(DUPLICATE_LINE, "this work order already plans that product for that slot");
            line.setProductId(request.productId());
            // Issue #128: a batch of the old product no longer fits.
            if (!request.batchSent()) line.setBatchId(null);
        }
        if (request.batchSent()) line.setBatchId(request.batch() == null ? null : requireBatch(request.batch(), line.getProductId()));
        // Issue #146: the Administrator may empty the column in the same step.
        if (Boolean.TRUE.equals(request.emptyColumn())) removals.emptyByCaller(order, slot.getId());
        if (otherProduct || request.plannedQuantity() != null) {
            boolean emptied = removals.emptiedHere(order, slot.getId())
                    || removals.ensure(order, slot.getId(), removals.toEmpty(order.getMachineId()), true);
            // Issue #193. A line planned before it can still be reduced to 0.
            if (otherProduct || request.plannedQuantity() > 0) requireOneProduct(order, slot, line.getProductId(), line.getId(), false);
            if (request.plannedQuantity() != null) {
                requireCapacity(slot, request.plannedQuantity(), emptied);
                line.setPlannedQuantity(request.plannedQuantity());
            }
        }
        lines.flush();
        entityManager.refresh(line);
        // Issue #137.
        auditWriter.write(com.fruitmachine.backend.audit.service.AuditActions.RESTOCK_LINE_UPDATED, com.fruitmachine.backend.audit.service.AuditActions.RESTOCK_LINE, line.getId(), before, snapshot(line, slot.getSlotCode()));
        changes.changed(order);
        return views.line(line.getId());
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_RESTOCK_PLAN)
    public void deleteLine(UUID workOrderId, UUID lineId) {
        WorkOrder order = workOrders.lockForPlanning(workOrderId);
        requireRestock(order);
        RestockLine line = lockLine(order, lineId);
        if (line.getLoadedQuantity() > 0) throw conflict(LINE_ALREADY_LOADED, "bowls were loaded against this line");
        // Issue #137.
        auditWriter.write(com.fruitmachine.backend.audit.service.AuditActions.RESTOCK_LINE_DELETED, com.fruitmachine.backend.audit.service.AuditActions.RESTOCK_LINE, line.getId(),
                snapshot(line, slots.findById(line.getSlotId()).map(MachineSlot::getSlotCode).orElse(null)), null);
        lines.delete(line);
        lines.flush();
        changes.changed(order);
    }

    // ---- helpers ----

    /**
     * @param toEmpty the machine's columns that must be emptied ({@link RestockRemovalPlanner#toEmpty})
     * @param sent    columns whose removal task comes with the same create request
     * @param sentEmptying of which with an EMPTY_COLUMN task
     */
    private RestockLine add(WorkOrder order, RestockLineInput input, Set<UUID> toEmpty, Set<UUID> sent, Set<UUID> sentEmptying) {
        MachineSlot slot = slots.findByIdAndMachineId(input.slotId(), order.getMachineId())
                .orElseThrow(() -> new BadRequestException("slotId must be a slot of the work order's machine"));
        if (slot.getStatus() == SlotStatus.INACTIVE) throw conflict(SLOT_INACTIVE, "slot " + slot.getSlotCode() + " is INACTIVE");
        activeProduct(input.productId());
        if (lines.existsByWorkOrderIdAndSlotIdAndProductId(order.getId(), slot.getId(), input.productId()))
            throw conflict(DUPLICATE_LINE, "this work order already plans that product for slot " + slot.getSlotCode());
        // Issue #130: the column to empty gets its removal task now, and is then planned up to its capacity.
        // Issue #146: an EMPTY_COLUMN task of the Administrator counts too; emptyColumn adds one first.
        if (Boolean.TRUE.equals(input.emptyColumn())) removals.emptyByCaller(order, slot.getId());
        boolean emptied = removals.emptiedHere(order, slot.getId()) || toEmpty.contains(slot.getId()) && sent.contains(slot.getId())
                || removals.ensure(order, slot.getId(), toEmpty, true);
        // Issue #193: before the space, so the Administrator sees the real reason first.
        requireOneProduct(order, slot, input.productId(), null, sentEmptying.contains(slot.getId()));
        requireCapacity(slot, input.plannedQuantity(), emptied);
        var line = new RestockLine();
        line.setWorkOrderId(order.getId());
        line.setMachineId(order.getMachineId());
        line.setSlotId(slot.getId());
        line.setProductId(input.productId());
        line.setPlannedQuantity(input.plannedQuantity());
        if (input.batchId() != null) line.setBatchId(requireBatch(input.batchId(), input.productId()));
        lines.saveAndFlush(line);
        // Read-only slot/product associations of a new or re-pointed line are only populated by a reload.
        entityManager.refresh(line);
        // Issue #137.
        auditWriter.write(com.fruitmachine.backend.audit.service.AuditActions.RESTOCK_LINE_ADDED, com.fruitmachine.backend.audit.service.AuditActions.RESTOCK_LINE, line.getId(), null, snapshot(line, slot.getSlotCode()));
        return line;
    }

    /** Issue #137: the line in an audit snapshot. */
    private static com.fasterxml.jackson.databind.node.ObjectNode snapshot(RestockLine line, String slotCode) {
        return com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("workOrderId", line.getWorkOrderId().toString())
                .put("slotCode", slotCode).put("productId", line.getProductId().toString()).put("plannedQuantity", line.getPlannedQuantity())
                .put("batchId", line.getBatchId() == null ? null : line.getBatchId().toString());
    }

    /** Issue #128: a batch the line can be loaded from (the rules of a load). */
    private UUID requireBatch(UUID batchId, UUID productId) {
        var batch = batches.findById(batchId).orElseThrow(() -> new ResourceNotFoundException("Product batch not found"));
        if (!batch.getProduct().getId().equals(productId))
            throw conflict(RestockExecutionService.BATCH_PRODUCT_MISMATCH, "batch " + batch.getBatchCode() + " is " + batch.getProduct().getName() + ", the line plans another product");
        if (!batch.getExpiresAt().isAfter(clock.instant().plus(orders.reservationTtl())))
            throw conflict(RestockExecutionService.BATCH_EXPIRED, "batch " + batch.getBatchCode() + " is expired or expires within the reservation hold");
        if (batch.isSaleBlocked()) throw conflict(com.fruitmachine.backend.inventory.service.InventoryLoader.BATCH_SALE_BLOCKED, "batch " + batch.getBatchCode() + " is off sale");
        return batch.getId();
    }

    private void activeProduct(UUID productId) {
        Product product = products.findById(productId).orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        if (product.getStatus() != ProductStatus.ACTIVE) throw conflict(PRODUCT_INACTIVE, "product " + product.getName() + " is not ACTIVE");
    }

    /**
     * Issue #193: one product per column. The work order plans no other product for it, and the bowls in it now are of the product unless
     * the work order takes all of them out: only an EMPTY_COLUMN task does (REMOVE_EXPIRED and REMOVE_DAMAGED leave the good bowls).
     * Loading checks the column again. Call it after the removal task of the column was added.
     *
     * @param lineId       the line being changed, null for a new one
     * @param emptyingSent the EMPTY_COLUMN task comes with the same create request
     */
    private void requireOneProduct(WorkOrder order, MachineSlot slot, UUID productId, UUID lineId, boolean emptyingSent) {
        lines.findPlannedProducts(order.getId(), slot.getId()).stream()
                .filter(l -> !l.getLineId().equals(lineId) && !l.getProductId().equals(productId)).findFirst().ifPresent(l -> {
                    String planned = l.getProductName();
                    throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.SLOT_PLANNED_FOR_ANOTHER_PRODUCT,
                            Map.of("slotCode", slot.getSlotCode(), "product", planned), SLOT_PLANNED_FOR_ANOTHER_PRODUCT + ": this work order already plans "
                            + planned + " for slot " + slot.getSlotCode() + "; a slot holds one product, change or delete that line first");
                });
        if (emptyingSent || removals.emptiedHere(order, slot.getId())) return;
        loader.otherProduct(slot, productId).ifPresent(p -> {
            throw new ConflictException(p.code(), p.params(), p.message() + ", plan the same product to refill it, or send emptyColumn: true to empty the column in this work order");
        });
    }

    /**
     * Issue #130: the planned bowls must fit next to the bowls that stay: none when the column is emptied in this work order, else the bowls
     * in it now (sales before check-in only free more space; loading checks the capacity again).
     */
    private void requireCapacity(MachineSlot slot, int planned, boolean emptied) {
        long staying = emptied ? 0 : items.countBySlotIdAndStatusIn(slot.getId(), com.fruitmachine.backend.inventory.service.InventoryLoader.PHYSICAL);
        long free = Math.max(0, slot.getCapacity() - staying);
        if (planned > free) {
            String message = "plannedQuantity " + planned + " exceeds the free space " + free + " of slot " + slot.getSlotCode() + " (capacity "
                    + slot.getCapacity() + ", " + staying + " bowl(s) staying); empty the column in this work order (emptyColumn: true) to plan up to the capacity";
            Map<String, Object> params = Map.of("free", free, "capacity", slot.getCapacity(), "staying", staying, "slotCode", slot.getSlotCode());
            // Issue #147: the numbers of the sentence.
            throw new BadRequestException(com.fruitmachine.backend.common.error.ErrorCode.EXCEEDS_FREE_SPACE, params, EXCEEDS_FREE_SPACE + ": " + message,
                    java.util.List.of(com.fruitmachine.backend.common.error.FieldErrorItem.of("plannedQuantity", com.fruitmachine.backend.common.error.ErrorCode.EXCEEDS_FREE_SPACE, params, message)));
        }
    }

    private RestockLine lockLine(WorkOrder order, UUID lineId) {
        RestockLine line = lines.findForUpdateById(lineId).orElseThrow(() -> new ResourceNotFoundException("Restock line not found"));
        if (!line.getWorkOrderId().equals(order.getId())) throw new ResourceNotFoundException("Restock line not found");
        return line;
    }

    static void requireRestock(WorkOrder order) {
        if (order.getType() != WorkOrderType.RESTOCK) throw new BadRequestException("restock lines are only for RESTOCK work orders");
    }

    static ConflictException conflict(String code, String message) {
        return new ConflictException(code + ": " + message);
    }

    private static boolean has(String authority) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getAuthorities().stream().anyMatch(a -> authority.equals(a.getAuthority()));
    }
}
