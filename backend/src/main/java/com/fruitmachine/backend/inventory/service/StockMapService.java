package com.fruitmachine.backend.inventory.service;

import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.inventory.dto.StockMapResponse;
import com.fruitmachine.backend.inventory.dto.StockMapResponse.StockMapCounts;
import com.fruitmachine.backend.inventory.dto.StockMapResponse.StockMapHead;
import com.fruitmachine.backend.inventory.dto.StockMapResponse.StockMapProduct;
import com.fruitmachine.backend.inventory.dto.StockMapResponse.StockMapSlot;
import com.fruitmachine.backend.inventory.enums.InventoryStatus;
import com.fruitmachine.backend.inventory.repository.InventoryItemRepository;
import com.fruitmachine.backend.inventory.repository.InventoryItemRepository.StockMapRow;
import com.fruitmachine.backend.machine.enums.SlotStatus;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.config.properties.OrderProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.function.ToLongFunction;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Issue #107: the inventory map of a machine in one call and one statement (one row per column and product present in it). */
@Service
@RequiredArgsConstructor
public class StockMapService {
    private final InventoryItemRepository items;
    private final Clock clock;
    private final ThresholdResolver thresholds;
    private final OrderProperties orders;
    private final com.fruitmachine.backend.workorder.service.MachineScope scope;

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    public StockMapResponse stockMap(UUID machineId) {
        scope.require(machineId);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        List<StockMapRow> rows = items.findStockMap(machineId, now, now.plus(orders.reservationTtl()));
        if (rows.isEmpty()) throw new ResourceNotFoundException("Machine not found");
        var bySlot = new LinkedHashMap<UUID, List<StockMapRow>>();
        // A machine without columns is one row without a slot.
        for (StockMapRow row : rows) if (row.getSlotId() != null) bySlot.computeIfAbsent(row.getSlotId(), id -> new ArrayList<>()).add(row);
        return new StockMapResponse(machineId, rows.getFirst().getMachineCode(), now, bySlot.values().stream().map(this::slot).toList());
    }

    private StockMapSlot slot(List<StockMapRow> rows) {
        StockMapRow first = rows.getFirst();
        var head = first.getHeadId() == null ? null : new StockMapHead(first.getHeadId(), InventoryStatus.valueOf(first.getHeadStatus()),
                first.getHeadProductId(), first.getHeadProductName(), first.getHeadBatchCode(), first.getHeadExpiresAt());
        int threshold = thresholds.lowStock(first.getSlotThreshold(), first.getMachineThreshold(), first.getSystemThreshold());
        boolean low = "ACTIVE".equals(first.getSlotStatus()) && first.getLowStockSellable() <= threshold;
        return new StockMapSlot(first.getSlotId(), first.getSlotCode(), SlotStatus.valueOf(first.getSlotStatus()), first.getCapacity(),
                first.getSlotThreshold(), threshold, first.getRefillTarget(), ThresholdResolver.refillTarget(first.getRefillTarget(), first.getCapacity()), low,
                first.getLowerOpen(), first.getUpperOpen(), first.getHeadReady(),
                new StockMapCounts(sum(rows, StockMapRow::getAvailable), sum(rows, StockMapRow::getReserved), sum(rows, StockMapRow::getExpired),
                        sum(rows, StockMapRow::getDispenseFailed), sum(rows, StockMapRow::getSellable)),
                head, rows.stream().filter(r -> r.getProductId() != null)
                        .map(r -> new StockMapProduct(r.getProductId(), r.getProductName(), r.getPresent())).toList());
    }

    private static long sum(List<StockMapRow> rows, ToLongFunction<StockMapRow> count) {
        return rows.stream().mapToLong(count).sum();
    }
}
