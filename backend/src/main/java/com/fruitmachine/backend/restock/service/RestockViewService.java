package com.fruitmachine.backend.restock.service;

import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.restock.dto.RestockLineResponse;
import com.fruitmachine.backend.restock.dto.RestockViewResponse;
import com.fruitmachine.backend.restock.entity.RestockLine;
import com.fruitmachine.backend.restock.repository.RestockLineRepository;
import com.fruitmachine.backend.restock.repository.RestockQueries;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.workorder.dto.WorkOrderRestockSummary;
import com.fruitmachine.backend.workorder.dto.WorkOrderResponse;
import com.fruitmachine.backend.workorder.enums.WorkOrderType;
import com.fruitmachine.backend.workorder.service.WorkOrderService;
import com.fruitmachine.backend.workorder.service.WorkOrderSummaryProvider;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read side of a restock (issue #68 §6) and the restockSummary of work order responses. */
@Service
@RequiredArgsConstructor
public class RestockViewService implements WorkOrderSummaryProvider {
    private final RestockLineRepository lines;
    private final RestockQueries queries;
    private final WorkOrderService workOrders;
    private final com.fruitmachine.backend.common.time.BusinessCalendar calendar;
    private final java.time.Clock clock;
    private final com.fruitmachine.backend.workorder.task.repository.WorkOrderTaskRepository tasks;
    private final com.fruitmachine.backend.inventory.repository.InventoryItemRepository items;

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_WORK_ORDER_READ_ASSIGNED)
    public RestockViewResponse view(UUID workOrderId) {
        // Visibility of the work order: 404 when the caller may not see it.
        WorkOrderResponse order = workOrders.get(workOrderId);
        if (order.type() != WorkOrderType.RESTOCK) throw new ResourceNotFoundException("Not a RESTOCK work order");
        List<RestockLineResponse> planned = lines(workOrderId);
        var commands = queries.linkedCommands(workOrderId).stream().map(c -> new RestockViewResponse.LinkedMaintenanceCommand(c.getId(), c.getCommandCode(),
                c.getOperation(), c.getStatus(), c.getReason(), c.getSlotCode(), c.getRemovedCount(), c.getReconciliationOutcome(), c.getCreatedAt())).toList();
        return new RestockViewResponse(workOrderId, order.code(), order.status().name(), planned,
                planned.stream().mapToInt(RestockLineResponse::plannedQuantity).sum(), planned.stream().mapToInt(RestockLineResponse::loadedQuantity).sum(),
                commands, removedByReason(workOrderId));
    }

    /** Bowls removed by completed (or reconciled DONE) maintenance commands linked to the work order and (issue #125) by task results, by reason. */
    public Map<String, Integer> removedByReason(UUID workOrderId) {
        Map<String, Integer> removed = new TreeMap<>();
        for (var c : queries.linkedCommands(workOrderId)) {
            boolean applied = "COMPLETED".equals(c.getStatus()) || ("RECONCILED".equals(c.getStatus()) && "DONE".equals(c.getReconciliationOutcome()));
            if (applied && c.getRemovedCount() != null && c.getRemovedCount() > 0 && c.getReason() != null) removed.merge(c.getReason(), c.getRemovedCount(), Integer::sum);
        }
        for (var r : queries.taskResults(workOrderId)) {
            String reason = switch (r.getType()) {
                case "REMOVE_EXPIRED" -> "EXPIRED";
                case "REMOVE_DAMAGED" -> r.getReasonHint() != null ? r.getReasonHint() : "DAMAGED";
                default -> "RESTOCK";
            };
            removed.merge(reason, r.getReportedCount(), Integer::sum);
        }
        return removed;
    }

    @Transactional(readOnly = true)
    public RestockLineResponse line(UUID lineId) {
        RestockLine line = lines.findById(lineId).orElseThrow();
        return lines(line.getWorkOrderId()).stream().filter(l -> l.id().equals(lineId)).findFirst().orElseThrow();
    }

    List<RestockLineResponse> lines(UUID workOrderId) {
        List<RestockLine> planned = lines.findDetailsByWorkOrderId(workOrderId);
        if (planned.isEmpty()) return List.of();
        Map<UUID, List<RestockLineResponse.RestockLoad>> loads = lines.loads(planned.stream().map(RestockLine::getId).toList()).stream()
                .collect(Collectors.groupingBy(RestockLineRepository.Load::getLineId, LinkedHashMap::new, Collectors.mapping(l -> new RestockLineResponse.RestockLoad(
                        l.getBatchId(), l.getBatchCode(), l.getQuantity(), l.getLoadedAt(), l.getActorId(), l.getActorName()), Collectors.toList())));
        Map<UUID, List<RestockQueries.LoadableBatch>> defaults = loadable(planned.stream().filter(l -> l.getBatchId() == null).map(RestockLine::getProductId).distinct().toList());
        // Issue #164 (L6): bowls left of each chosen batch, for batchShort.
        Map<UUID, Long> chosenLeft = new HashMap<>();
        for (RestockLine l : planned) if (l.getBatchId() != null && !chosenLeft.containsKey(l.getBatchId()))
            chosenLeft.put(l.getBatchId(), queries.remaining(l.getBatchId()));
        // Issue #130: per column, its stock now and its removal task.
        java.time.Instant now = clock.instant();
        Map<UUID, List<com.fruitmachine.backend.workorder.task.entity.WorkOrderTask>> ofSlot = tasks.findByWorkOrder(workOrderId).stream()
                .collect(Collectors.groupingBy(com.fruitmachine.backend.workorder.task.entity.WorkOrderTask::getSlotId));
        Map<UUID, RestockLineResponse.SlotStock> stock = new HashMap<>();
        Map<UUID, RestockLineResponse.RemovalTask> removal = new HashMap<>();
        for (RestockLine l : planned) {
            UUID slotId = l.getSlotId();
            if (stock.containsKey(slotId)) continue;
            List<com.fruitmachine.backend.inventory.entity.InventoryItem> bowls = items.findHeadCandidates(slotId,
                    com.fruitmachine.backend.inventory.service.InventoryLoader.PHYSICAL, org.springframework.data.domain.Pageable.unpaged());
            int capacity = l.getSlot().getCapacity();
            stock.put(slotId, new RestockLineResponse.SlotStock(bowls.size(), capacity, Math.max(0, capacity - bowls.size())));
            RestockRemovalPlanner.removalTask(ofSlot.getOrDefault(slotId, List.of())).ifPresent(t -> removal.put(slotId, new RestockLineResponse.RemovalTask(
                    t.getId(), t.getType().name(), t.getStatus().name(),
                    t.getStatus() == com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskStatus.OPEN
                            ? com.fruitmachine.backend.workorder.task.service.WorkOrderTaskService.expected(t, bowls, now, null) : null)));
        }
        return planned.stream().map(l -> {
            var chosen = l.getBatch();
            int needed = Math.max(0, l.getPlannedQuantity() - l.getLoadedQuantity());
            var fallback = chosen == null ? defaultBatch(defaults.get(l.getProductId()), needed) : null;
            long left = chosen != null ? chosenLeft.getOrDefault(chosen.getId(), 0L) : fallback == null ? 0 : fallback.getRemaining();
            boolean short_ = needed > 0 && left < needed;
            return new RestockLineResponse(l.getId(), l.getWorkOrderId(), l.getSlotId(), l.getSlot().getSlotCode(), l.getProductId(),
                    l.getProduct().getName(), l.getPlannedQuantity(), l.getLoadedQuantity(), l.getVarianceReason(), loads.getOrDefault(l.getId(), List.of()),
                    chosen != null ? chosen.getId() : fallback == null ? null : fallback.getId(),
                    chosen != null ? chosen.getBatchCode() : fallback == null ? null : fallback.getBatchCode(),
                    chosen != null ? chosen.getExpiresAt() : fallback == null ? null : fallback.getExpiresAt(), chosen != null,
                    stock.get(l.getSlotId()), removal.get(l.getSlotId()), short_);
        }).toList();
    }

    /** Issue #128: the FEFO default per product, the batch suggested for restocking (suggestedBatchId). */
    public Map<UUID, RestockQueries.LoadableBatch> defaultBatches(List<UUID> productIds) {
        if (productIds.isEmpty()) return Map.of();
        Map<UUID, RestockQueries.LoadableBatch> first = new java.util.HashMap<>();
        for (var batch : queries.loadableBatches(productIds, calendar.dayEnd(calendar.today(clock.instant())))) first.putIfAbsent(batch.getProductId(), batch);
        return first;
    }

    /** Issue #164 (L6): loadable batches per product, first expiry first. */
    public Map<UUID, List<RestockQueries.LoadableBatch>> loadable(List<UUID> productIds) {
        if (productIds.isEmpty()) return Map.of();
        return queries.loadableBatches(productIds, calendar.dayEnd(calendar.today(clock.instant()))).stream()
                .collect(Collectors.groupingBy(RestockQueries.LoadableBatch::getProductId, LinkedHashMap::new, Collectors.toList()));
    }

    /** Issue #164 (L6): the default batch of a line: the first to expire with {@code needed} bowls left, else the first to expire. */
    public static RestockQueries.LoadableBatch defaultBatch(List<RestockQueries.LoadableBatch> batches, int needed) {
        if (batches == null || batches.isEmpty()) return null;
        return batches.stream().filter(b -> b.getRemaining() >= needed).findFirst().orElse(batches.getFirst());
    }

    @Override
    public Map<UUID, WorkOrderRestockSummary> restockSummaries(Collection<UUID> workOrderIds) {
        if (workOrderIds.isEmpty()) return Map.of();
        return lines.totals(workOrderIds).stream().collect(Collectors.toMap(RestockLineRepository.Totals::getWorkOrderId,
                t -> new WorkOrderRestockSummary(t.getLines().intValue(), t.getPlanned().intValue(), t.getLoaded().intValue(), t.getVariance().intValue())));
    }
}
