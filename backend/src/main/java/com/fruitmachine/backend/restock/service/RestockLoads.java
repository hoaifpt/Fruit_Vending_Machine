package com.fruitmachine.backend.restock.service;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.config.properties.OrderProperties;
import com.fruitmachine.backend.inventory.service.InventoryLoader;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.machine.enums.SlotStatus;
import com.fruitmachine.backend.maintenance.dto.MaintenanceLoadInput;
import com.fruitmachine.backend.maintenance.entity.MaintenanceCommand;
import com.fruitmachine.backend.maintenance.entity.MaintenanceCommandLoad;
import com.fruitmachine.backend.product.batch.repository.ProductBatchRepository;
import com.fruitmachine.backend.product.entity.ProductBatch;
import com.fruitmachine.backend.product.enums.ProductStatus;
import com.fruitmachine.backend.product.repository.ProductRepository;
import com.fruitmachine.backend.restock.entity.RestockLine;
import com.fruitmachine.backend.restock.repository.RestockLineRepository;
import com.fruitmachine.backend.restock.repository.RestockQueries;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.repository.WorkOrderRepository;
import com.fruitmachine.backend.workorder.service.WorkOrderService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issue #118: the loads entered with a CLOSE_UPPER. Checked when the command is requested (the rules of the loads endpoint, read without
 * locks) and, for what stock can hold, again when the gate is closed: only then the bowls and their LOAD history exist.
 */
@Component
@RequiredArgsConstructor
public class RestockLoads {
    public static final String BATCH_REQUIRED = "BATCH_REQUIRED";

    private final RestockLineRepository lines;
    private final RestockQueries queries;
    private final ProductRepository products;
    private final ProductBatchRepository batches;
    private final InventoryLoader loader;
    private final WorkOrderRepository workOrders;
    private final WorkOrderService workOrderService;
    private final OrderProperties orders;

    /** The loads of the request with their batches; 404 / 409 when one of them breaks a loading rule. */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<MaintenanceCommandLoad> check(WorkOrder order, MachineSlot slot, List<MaintenanceLoadInput> inputs, Instant now) {
        if (slot.getStatus() == SlotStatus.INACTIVE) throw conflict(RestockPlanningService.SLOT_INACTIVE, "slot is INACTIVE");
        Instant holdUntil = now.plus(orders.reservationTtl());
        var loads = new ArrayList<MaintenanceCommandLoad>();
        var chosen = new ArrayList<ProductBatch>();
        var seen = new HashSet<String>();
        for (MaintenanceLoadInput input : inputs) {
            RestockLine line = lines.findById(input.lineId()).filter(l -> l.getWorkOrderId().equals(order.getId()) && l.getSlotId().equals(slot.getId()))
                    .orElseThrow(() -> new ResourceNotFoundException("Restock line not found on this slot of the work order"));
            if (line.getBatchId() != null && input.batchId() != null && !input.batchId().equals(line.getBatchId()))
                throw conflict(RestockExecutionService.BATCH_NOT_LINE_BATCH, "this line is loaded from its chosen batch");
            UUID batchId = line.getBatchId() != null ? line.getBatchId() : input.batchId();
            ProductBatch batch = batchId == null ? firstToExpire(line, input.quantity(), holdUntil)
                    : batches.findById(batchId).orElseThrow(() -> new ResourceNotFoundException("Product batch not found"));
            if (!seen.add(line.getId() + "/" + batch.getId())) throw new BadRequestException("one load per restock line and batch");
            if (!batch.getProduct().getId().equals(line.getProductId()))
                throw conflict(RestockExecutionService.BATCH_PRODUCT_MISMATCH, "the batch is " + batch.getProduct().getName() + ", the line plans another product");
            if (batch.getProduct().getStatus() != ProductStatus.ACTIVE) throw conflict(RestockPlanningService.PRODUCT_INACTIVE, "product is not ACTIVE");
            if (!batch.getExpiresAt().isAfter(holdUntil))
                throw conflict(RestockExecutionService.BATCH_EXPIRED, "the batch is expired or expires within the reservation hold");
            if (!Boolean.TRUE.equals(input.acknowledgeExpiryInversion()) && (!queries.laterExpiring(slot.getId(), batch.getExpiresAt()).isEmpty()
                    || chosen.stream().anyMatch(b -> b.getExpiresAt().isAfter(batch.getExpiresAt()))))
                throw conflict(RestockExecutionService.EXPIRY_INVERSION, "batch " + batch.getBatchCode() + " expires earlier than bowls below it in the column, so it would be "
                        + "trapped behind them. Empty the column first or send acknowledgeExpiryInversion=true");
            var load = new MaintenanceCommandLoad();
            load.setRestockLineId(line.getId());
            load.setBatchId(batch.getId());
            load.setPosition(loads.size());
            load.setQuantity(input.quantity());
            load.setExpiryInversionAcknowledged(Boolean.TRUE.equals(input.acknowledgeExpiryInversion()));
            loads.add(load);
            chosen.add(batch);
        }
        problem(slot, loads, byId(chosen)).ifPresent(p -> { throw p.exception(); });
        return loads;
    }

    /** Products, then batches in id order, before the slot: the global loading order. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<UUID, ProductBatch> lock(List<MaintenanceCommandLoad> loads) {
        List<UUID> ids = loads.stream().map(MaintenanceCommandLoad::getBatchId).distinct().sorted().toList();
        ids.stream().map(id -> batches.findProductIdById(id).orElseThrow()).distinct().sorted().forEach(id -> products.findForUpdateById(id).orElseThrow());
        return byId(ids.stream().map(id -> batches.findForUpdateById(id).orElseThrow()).toList());
    }

    /** Why the column cannot hold these bowls, with all of them counted together; never throws. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<InventoryLoader.Problem> problem(MachineSlot slot, List<MaintenanceCommandLoad> loads, Map<UUID, ProductBatch> locked) {
        int total = 0;
        com.fruitmachine.backend.product.entity.Product product = null;
        var perBatch = new HashMap<UUID, Integer>();
        for (MaintenanceCommandLoad load : loads) {
            ProductBatch batch = locked.get(load.getBatchId());
            if (product != null && !product.getId().equals(batch.getProduct().getId()))
                return Optional.of(new InventoryLoader.Problem(com.fruitmachine.backend.common.error.ErrorCode.SLOT_HOLDS_ANOTHER_PRODUCT,
                        Map.of("slotCode", slot.getSlotCode(), "products", List.of(product.getName())),
                        InventoryLoader.SLOT_HOLDS_ANOTHER_PRODUCT + ": the loads are of different products; a slot holds one product"));
            product = batch.getProduct();
            total += load.getQuantity();
            var found = loader.problem(batch, slot, total, perBatch.merge(batch.getId(), load.getQuantity(), Integer::sum));
            if (found.isPresent()) return found;
        }
        return Optional.empty();
    }

    /** The gate is closed on the loaded bowls. The caller holds the locks of {@link #lock} and the slot, and found no {@link #problem}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void apply(MaintenanceCommand command, MachineSlot slot, List<MaintenanceCommandLoad> loads, Map<UUID, ProductBatch> locked, Instant now) {
        WorkOrder order = workOrders.findById(command.getWorkOrderId()).orElseThrow();
        Instant at = now;
        for (MaintenanceCommandLoad load : loads) {
            RestockLine line = lines.findForUpdateById(load.getRestockLineId()).orElseThrow();
            ProductBatch batch = locked.get(load.getBatchId());
            loader.load(batch, slot, command.getMachineId(), load.getQuantity(), command.getRequestedBy(), line.getId(), "Nạp hàng theo phiếu " + order.getCode(), at, true);
            // Strictly increasing over the whole command, so the first load is sold first.
            at = at.plusNanos(1000L * load.getQuantity());
            line.setLoadedQuantity(line.getLoadedQuantity() + load.getQuantity());
            lines.flush();
            workOrderService.recordNote(order, command.getRequestedBy(), "Đã nạp " + load.getQuantity() + " hộp lô " + batch.getBatchCode() + " vào ngăn " + slot.getSlotCode(),
                    JsonNodeFactory.instance.objectNode().put("lineId", line.getId().toString()).put("batchId", batch.getId().toString())
                            .put("batchCode", batch.getBatchCode()).put("quantity", load.getQuantity()).put("slotCode", slot.getSlotCode())
                            .put("commandId", command.getId().toString()));
        }
    }

    private ProductBatch firstToExpire(RestockLine line, int quantity, Instant holdUntil) {
        var batch = batches.findLoadable(line.getProductId(), holdUntil, Limit.of(1)).stream().findFirst()
                .orElseThrow(() -> conflict(BATCH_REQUIRED, "no sellable batch of this product has bowls left; send batchId"));
        if (batch.getRemaining() < quantity)
            throw conflict(BATCH_REQUIRED, "the batch that expires first has only " + batch.getRemaining() + " bowl(s) left; send batchId for every batch that was loaded");
        return batches.findById(batch.getId()).orElseThrow();
    }

    private static Map<UUID, ProductBatch> byId(List<ProductBatch> chosen) {
        var map = new HashMap<UUID, ProductBatch>();
        chosen.forEach(b -> map.put(b.getId(), b));
        return map;
    }

    private static ConflictException conflict(String code, String message) {
        return new ConflictException(code + ": " + message);
    }
}
