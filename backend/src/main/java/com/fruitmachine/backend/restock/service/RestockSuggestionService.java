package com.fruitmachine.backend.restock.service;

import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.common.time.BusinessCalendar;
import com.fruitmachine.backend.config.properties.OrderProperties;
import com.fruitmachine.backend.inventory.service.ThresholdResolver;
import com.fruitmachine.backend.machine.repository.MachineRepository;
import com.fruitmachine.backend.restock.dto.RestockSuggestionResponse;
import com.fruitmachine.backend.restock.dto.RestockSuggestionResponse.Action;
import com.fruitmachine.backend.restock.repository.RestockQueries;
import com.fruitmachine.backend.security.permission.Permissions;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Per-slot restock suggestions (issue #68 §2) from one aggregate query. A column that holds an expired, failed, expiring-today, off-sale (issue #114) or
 * blocking head bowl cannot be fixed by loading on top (FIFO: the bad bowl stays first): EMPTY_THEN_LOAD. A healthy column with
 * at most its effective threshold of sellable bowls and fewer than its refill target in it: LOAD. Otherwise NONE. Issue #110: what is
 * to be loaded names a batch (first expiry first out); thresholds and targets come from ThresholdResolver.
 */
@Service
@RequiredArgsConstructor
@EnableConfigurationProperties(OrderProperties.class)
public class RestockSuggestionService {
    private final RestockQueries queries;
    private final MachineRepository machines;
    private final ThresholdResolver thresholds;
    private final OrderProperties orders;
    private final BusinessCalendar calendar;
    private final Clock clock;

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_RESTOCK_PLAN)
    public RestockSuggestionResponse suggestions(UUID machineId) {
        return compute(machineId);
    }

    /** Same computation for internal callers (planning from suggestions); the caller has checked permissions. */
    @Transactional(readOnly = true)
    public RestockSuggestionResponse compute(UUID machineId) {
        var machine = machines.findById(machineId).orElseThrow(() -> new ResourceNotFoundException("Machine not found"));
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Instant hold = now.plus(orders.reservationTtl());
        Instant dayEnd = calendar.dayEnd(calendar.today(now));
        int inherited = thresholds.machineDefault(machineId);
        List<RestockQueries.SlotState> states = queries.slotStates(machineId, now, hold, dayEnd);
        List<UUID> products = states.stream().map(RestockSuggestionService::productToLoad).filter(Objects::nonNull).distinct().toList();
        Map<UUID, List<RestockQueries.LoadableBatch>> batches = products.isEmpty() ? Map.of()
                : queries.loadableBatches(products, dayEnd).stream().collect(Collectors.groupingBy(RestockQueries.LoadableBatch::getProductId));
        List<RestockSuggestionResponse.SlotSuggestion> slots = states.stream().map(s -> {
            boolean active = "ACTIVE".equals(s.getSlotStatus());
            String head = s.getHeadStatus();
            if ("AVAILABLE".equals(head) && s.getHeadExpiresAt() != null && !s.getHeadExpiresAt().isAfter(now)) head = "EXPIRED";
            boolean headSellable = "AVAILABLE".equals(head) && !s.getHeadBlocked() && s.getHeadExpiresAt() != null && s.getHeadExpiresAt().isAfter(hold);
            boolean headBlocks = head != null && !headSellable && !"RESERVED".equals(head);
            long sellable = headSellable && active && !s.getLowerOpen() && !s.getUpperOpen() && s.getHeadReady() ? s.getAvailable() : 0;
            int capacity = s.getCapacity();
            int threshold = s.getLowStockThreshold() == null ? inherited : s.getLowStockThreshold();
            int target = ThresholdResolver.refillTarget(s.getRefillTarget(), capacity);
            Action action;
            int load;
            if ("INACTIVE".equals(s.getSlotStatus())) {
                action = Action.NONE;
                load = 0;
            } else if (s.getExpired() > 0 || s.getFailed() > 0 || s.getExpiringToday() > 0 || s.getBlocked() > 0 || headBlocks) {
                action = Action.EMPTY_THEN_LOAD;
                load = target;
            } else if (sellable > threshold || s.getPhysical() >= target) {
                action = Action.NONE;
                load = 0;
            } else {
                action = Action.LOAD;
                load = (int) (target - s.getPhysical());
            }
            var product = s.getProductId() == null ? null : new RestockSuggestionResponse.CurrentProduct(s.getProductId(), s.getProductName());
            var toLoad = productToLoad(s) == null ? null : new RestockSuggestionResponse.CurrentProduct(productToLoad(s),
                    s.getProductId() == null ? s.getLastProductName() : s.getProductName());
            var batch = load <= 0 || toLoad == null ? null : batch(batches.getOrDefault(toLoad.id(), List.of()), load);
            List<String> alerts = s.getAlertTypes() == null ? List.of() : Arrays.asList(s.getAlertTypes().split(","));
            return new RestockSuggestionResponse.SlotSuggestion(s.getSlotId(), s.getSlotCode(), capacity, s.getSlotStatus(), s.getLowerOpen(), s.getUpperOpen(), s.getHeadReady(),
                    s.getPhysical(), sellable, s.getExpired(), s.getExpiringToday(), s.getFailed(), head, product, action, load, alerts, threshold, target,
                    toLoad, batch == null ? null : batch.id(), batch == null ? null : batch.code(), batch,
                    load > 0 && toLoad != null && (batch == null || batch.remaining() < load), s.getBlocked());
        }).toList();
        return new RestockSuggestionResponse(machineId, machine.getCode(), inherited, slots);
    }

    private static UUID productToLoad(RestockQueries.SlotState slot) {
        return slot.getProductId() == null ? slot.getLastProductId() : slot.getProductId();
    }

    /**
     * The first to expire with enough bowls left; issue #164 (L6): else the first to expire (the restock line default uses the same rule).
     * {@code batches} is in expiry order.
     */
    private static RestockSuggestionResponse.SuggestedBatch batch(List<RestockQueries.LoadableBatch> batches, int quantity) {
        RestockQueries.LoadableBatch best = null;
        for (var candidate : batches) {
            if (candidate.getRemaining() >= quantity) {
                best = candidate;
                break;
            }
            if (best == null) best = candidate;
        }
        return best == null ? null : new RestockSuggestionResponse.SuggestedBatch(best.getId(), best.getBatchCode(), best.getExpiresAt(), best.getRemaining());
    }
}
