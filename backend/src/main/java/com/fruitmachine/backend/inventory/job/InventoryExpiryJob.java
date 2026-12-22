package com.fruitmachine.backend.inventory.job;

import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import org.springframework.context.ApplicationEventPublisher;
import java.util.UUID;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Issue #164 (RUN-5): AVAILABLE bowls whose batch expired become EXPIRED, each with an EXPIRE inventory transaction (performed_by NULL), in
 * pages of {@link #PAGE}, each page in its own transaction. RESERVED bowls (a live order) are left alone and taken by a later run once the order
 * is over. The kiosk catalog and the reservation keep their own expiry check for the time between two runs.
 */
@Slf4j
@Component
public class InventoryExpiryJob {
    public static final int PAGE = 500;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final ApplicationEventPublisher events;

    public InventoryExpiryJob(JdbcTemplate jdbc, PlatformTransactionManager transactions, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.events = events;
        this.transaction = new TransactionTemplate(transactions);
    }

    /** @return how many bowls became EXPIRED */
    public int sweep(Instant now) {
        Timestamp at = Timestamp.from(now.truncatedTo(ChronoUnit.MICROS));
        int total = 0;
        while (true) {
            Integer page = transaction.execute(status -> {
                var rows = jdbc.queryForList("""
                        SELECT i.id, s.machine_id, i.slot_id FROM inventory_items i
                          JOIN product_batches b ON b.id = i.batch_id LEFT JOIN machine_slots s ON s.id = i.slot_id
                         WHERE i.status = 'AVAILABLE' AND b.expires_at <= ?
                         ORDER BY i.id LIMIT ? FOR UPDATE OF i SKIP LOCKED""", at, PAGE);
                for (var row : rows) {
                    jdbc.update("UPDATE inventory_items SET status = 'EXPIRED', updated_at = GREATEST(now(), created_at) WHERE id = ? AND status = 'AVAILABLE'",
                            row.get("id"));
                    jdbc.update("""
                            INSERT INTO inventory_transactions (inventory_item_id, machine_id, slot_id, type, reason, status_before, status_after)
                            VALUES (?, ?, ?, 'EXPIRE', 'Batch expired', 'AVAILABLE', 'EXPIRED')""", row.get("id"), row.get("machine_id"), row.get("slot_id"));
                }
                // Issue #185: one per column.
                rows.stream().map(row -> DataChangedEvent.of(RealtimeTopic.INVENTORY, (UUID) row.get("slot_id"), (UUID) row.get("machine_id"))).distinct()
                        .forEach(events::publishEvent);
                return rows.size();
            });
            total += page == null ? 0 : page;
            if (page == null || page < PAGE) break;
        }
        if (total > 0) log.info("{} expired bowl(s) marked EXPIRED", total);
        return total;
    }

    /** The schedule only; tests call {@link #sweep} directly. */
    @Component
    @RequiredArgsConstructor
    @ConditionalOnProperty(name = "app.inventory.expiry-sweep.enabled", havingValue = "true", matchIfMissing = true)
    static class Tick {
        private final InventoryExpiryJob job;
        private final Clock clock;

        @Scheduled(fixedDelayString = "${app.inventory.expiry-sweep.interval:PT5M}")
        public void run() {
            try {
                job.sweep(clock.instant());
            } catch (RuntimeException ex) {
                log.error("Expired bowls could not be marked: {}", ex.getClass().getSimpleName());
            }
        }
    }
}
