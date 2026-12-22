package com.fruitmachine.backend.order.service;

import com.fruitmachine.backend.config.properties.OrderProperties;
import com.fruitmachine.backend.order.entity.Order;
import com.fruitmachine.backend.order.enums.OrderStatus;
import com.fruitmachine.backend.order.repository.OrderRepository;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Releases reservations of unpaid orders past expires_at; each order runs in its own transaction. */
@Slf4j
@Service
@EnableConfigurationProperties(OrderProperties.class)
public class OrderExpiryService {
    private final OrderRepository orders;
    private final OrderReservationService reservations;
    private final OrderProperties properties;
    private final Clock clock;
    private final TransactionTemplate transaction;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final org.springframework.context.ApplicationEventPublisher events;

    public OrderExpiryService(OrderRepository orders, OrderReservationService reservations, OrderProperties properties,
            Clock clock, PlatformTransactionManager transactionManager, org.springframework.jdbc.core.JdbcTemplate jdbc,
            org.springframework.context.ApplicationEventPublisher events) {
        this.orders = orders;
        this.reservations = reservations;
        this.properties = properties;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactionManager);
        this.jdbc = jdbc;
        this.events = events;
    }

    /**
     * Issue #158 (BE-3): RESERVED bowls whose order is finished (or that belong to no order). CANCELLED order → AVAILABLE (RETURN); any other
     * finished order, or none → DISPENSE_FAILED (ADJUSTMENT: the column needs a check) and a WARN. The allocation is released. Live orders
     * (PENDING_PAYMENT, PAID, DISPENSING) are left to the expiry sweep and the dispense flow. Locked rows of others are skipped.
     *
     * @return how many bowls were set right
     */
    public int sweepOrphans() {
        Integer fixed = transaction.execute(status -> {
            java.sql.Timestamp now = java.sql.Timestamp.from(clock.instant().truncatedTo(ChronoUnit.MICROS));
            List<java.util.Map<String, Object>> rows = jdbc.queryForList("""
                    SELECT i.id AS item_id, s.machine_id, i.slot_id, o.id AS order_id, o.order_code, o.status AS order_status
                      FROM inventory_items i JOIN machine_slots s ON s.id = i.slot_id
                      LEFT JOIN order_item_allocations a ON a.inventory_item_id = i.id AND a.status = 'RESERVED'
                      LEFT JOIN order_items oi ON oi.id = a.order_item_id LEFT JOIN orders o ON o.id = oi.order_id
                     WHERE i.status = 'RESERVED' AND (o.id IS NULL OR o.status NOT IN ('PENDING_PAYMENT', 'PAID', 'DISPENSING'))
                     ORDER BY i.id LIMIT ? FOR UPDATE OF i SKIP LOCKED""", properties.expirySweep().batchSize());
            for (var row : rows) {
                boolean cancelled = "CANCELLED".equals(row.get("order_status"));
                String after = cancelled ? "AVAILABLE" : "DISPENSE_FAILED";
                jdbc.update("UPDATE inventory_items SET status = ?, reserved_at = CASE WHEN ? THEN NULL ELSE reserved_at END, updated_at = GREATEST(now(), created_at) WHERE id = ?",
                        after, cancelled, row.get("item_id"));
                jdbc.update("""
                        INSERT INTO inventory_transactions (inventory_item_id, machine_id, slot_id, type, reference_id, reason, status_before, status_after)
                        VALUES (?, ?, ?, ?, ?, 'ORPHAN_RESERVATION', 'RESERVED', ?)""", row.get("item_id"), row.get("machine_id"), row.get("slot_id"),
                        cancelled ? "RETURN" : "ADJUSTMENT", row.get("order_id"), after);
                jdbc.update("UPDATE order_item_allocations SET status = 'RELEASED', released_at = GREATEST(?, created_at), updated_at = GREATEST(now(), created_at)"
                        + " WHERE inventory_item_id = ? AND status = 'RESERVED'", now, row.get("item_id"));
                if (cancelled) log.info("Reserved bowl {} of cancelled order {} returned to AVAILABLE", row.get("item_id"), row.get("order_code"));
                else log.warn("Reserved bowl {} of finished order {} ({}) set DISPENSE_FAILED: check the column", row.get("item_id"),
                        row.get("order_code"), row.get("order_status"));
            }
            // Issue #185: one per column.
            rows.stream().map(row -> DataChangedEvent.of(RealtimeTopic.INVENTORY, (UUID) row.get("slot_id"), (UUID) row.get("machine_id"))).distinct()
                    .forEach(events::publishEvent);
            return rows.size();
        });
        return fixed == null ? 0 : fixed;
    }

    /** Expires one batch of due orders and returns how many were released. A failing order never blocks the others. */
    public int sweep() {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        List<UUID> due = orders.findExpiredIds(OrderStatus.PENDING_PAYMENT, now, PageRequest.of(0, properties.expirySweep().batchSize()));
        int released = 0;
        for (UUID id : due) {
            try {
                if (Boolean.TRUE.equals(transaction.execute(status -> expire(id)))) released++;
            } catch (RuntimeException ex) {
                // Never log request data or secrets; the order id is an internal identifier.
                log.warn("Could not expire order {}: {}", id, ex.getClass().getSimpleName());
            }
        }
        return released;
    }

    private boolean expire(UUID id) {
        // Lock then recheck: a concurrent cancel, payment or second instance may already have handled the order.
        Order order = orders.findForUpdateById(id).orElse(null);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (order == null || order.getStatus() != OrderStatus.PENDING_PAYMENT
                || order.getExpiresAt() == null || order.getExpiresAt().isAfter(now)) {
            return false;
        }
        reservations.release(order, OrderReservationService.REASON_EXPIRED, now);
        return true;
    }
}
