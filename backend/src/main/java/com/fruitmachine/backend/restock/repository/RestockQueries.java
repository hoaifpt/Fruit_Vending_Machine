package com.fruitmachine.backend.restock.repository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Read-only aggregate queries of the restock workflow; nothing is locked. */
public interface RestockQueries extends Repository<com.fruitmachine.backend.restock.entity.RestockLine, UUID> {
    interface SlotState {
        UUID getSlotId(); String getSlotCode(); Integer getCapacity(); String getSlotStatus(); Boolean getLowerOpen(); Boolean getUpperOpen(); Boolean getHeadReady();
        Long getPhysical(); Long getAvailable(); Long getExpired(); Long getExpiringToday(); Long getFailed(); Long getBlocked(); Boolean getHeadBlocked();
        String getHeadStatus(); Instant getHeadExpiresAt(); UUID getProductId(); String getProductName(); String getAlertTypes();
        Integer getLowStockThreshold(); Integer getRefillTarget(); UUID getLastProductId(); String getLastProductName();
    }

    /**
     * Every slot of the machine in one statement: physical bowls (AVAILABLE, RESERVED, EXPIRED, DISPENSE_FAILED), AVAILABLE bowls that
     * outlive the reservation hold, expired (status or date), expiring today, failed, the head (earliest loaded), the product of the most
     * recently loaded physical bowl (for an empty column also the last product it ever held), the open slot alert types, and the slot's
     * own threshold and refill target.
     */
    @Query(value = """
            WITH phys AS (
                SELECT i.id, i.slot_id, i.status, i.loaded_at, b.expires_at, b.product_id, b.sale_blocked
                FROM inventory_items i JOIN product_batches b ON b.id = i.batch_id JOIN machine_slots s ON s.id = i.slot_id
                WHERE s.machine_id = :machineId AND i.status IN ('AVAILABLE', 'RESERVED', 'EXPIRED', 'DISPENSE_FAILED')
            ), heads AS (
                SELECT DISTINCT ON (slot_id) slot_id, status, expires_at, sale_blocked FROM phys ORDER BY slot_id, loaded_at, id
            ), latest AS (
                SELECT DISTINCT ON (slot_id) slot_id, product_id FROM phys ORDER BY slot_id, loaded_at DESC, id DESC
            ), counts AS (
                SELECT slot_id, count(*) AS physical,
                       count(*) FILTER (WHERE status = 'AVAILABLE' AND expires_at > :holdDeadline AND NOT sale_blocked) AS available,
                       count(*) FILTER (WHERE sale_blocked) AS blocked,
                       count(*) FILTER (WHERE status = 'EXPIRED' OR (status = 'AVAILABLE' AND expires_at <= :now)) AS expired,
                       count(*) FILTER (WHERE status = 'AVAILABLE' AND expires_at > :now AND expires_at < :dayEnd) AS expiring_today,
                       count(*) FILTER (WHERE status = 'DISPENSE_FAILED') AS failed
                FROM phys GROUP BY slot_id
            ), open_alerts AS (
                SELECT slot_id, string_agg(DISTINCT type, ',' ORDER BY type) AS types
                FROM alerts WHERE machine_id = :machineId AND slot_id IS NOT NULL AND status <> 'RESOLVED' GROUP BY slot_id
            )
            SELECT s.id AS "slotId", s.slot_code AS "slotCode", s.capacity AS "capacity", s.status AS "slotStatus", s.lower_open AS "lowerOpen", s.upper_open AS "upperOpen", s.head_ready AS "headReady",
                   coalesce(c.physical, 0) AS "physical", coalesce(c.available, 0) AS "available", coalesce(c.expired, 0) AS "expired",
                   coalesce(c.expiring_today, 0) AS "expiringToday", coalesce(c.failed, 0) AS "failed",
                   coalesce(c.blocked, 0) AS "blocked", coalesce(h.sale_blocked, FALSE) AS "headBlocked",
                   h.status AS "headStatus", h.expires_at AS "headExpiresAt", p.id AS "productId", p.name AS "productName", a.types AS "alertTypes",
                   s.low_stock_threshold AS "lowStockThreshold", s.refill_target AS "refillTarget", q.id AS "lastProductId", q.name AS "lastProductName"
            FROM machine_slots s
            LEFT JOIN counts c ON c.slot_id = s.id LEFT JOIN heads h ON h.slot_id = s.id LEFT JOIN latest l ON l.slot_id = s.id
            LEFT JOIN products p ON p.id = l.product_id LEFT JOIN open_alerts a ON a.slot_id = s.id
            LEFT JOIN LATERAL (
                SELECT b.product_id FROM inventory_items i JOIN product_batches b ON b.id = i.batch_id
                WHERE c.slot_id IS NULL AND i.slot_id = s.id ORDER BY i.loaded_at DESC, i.id DESC LIMIT 1
            ) last ON TRUE LEFT JOIN products q ON q.id = last.product_id
            WHERE s.machine_id = :machineId
            ORDER BY s.slot_code, s.id""", nativeQuery = true)
    List<SlotState> slotStates(@Param("machineId") UUID machineId, @Param("now") Instant now, @Param("holdDeadline") Instant holdDeadline,
            @Param("dayEnd") Instant dayEnd);

    /** Issue #110: batches that can still be loaded: bowls left of the declared quantity, expiring after today, not taken off sale (issue #114), first expiry first. */
    interface LoadableBatch {
        UUID getId(); UUID getProductId(); String getBatchCode(); Instant getExpiresAt(); Long getRemaining();
    }

    @Query(value = """
            SELECT * FROM (
                SELECT b.id AS "id", b.product_id AS "productId", b.batch_code AS "batchCode", b.expires_at AS "expiresAt",
                       b.quantity - (SELECT count(*) FROM inventory_items i WHERE i.batch_id = b.id) AS "remaining"
                FROM product_batches b JOIN products p ON p.id = b.product_id
                WHERE b.product_id IN (:productIds) AND p.status = 'ACTIVE' AND NOT b.sale_blocked AND b.expires_at >= :dayEnd
            ) x WHERE x."remaining" > 0 ORDER BY x."expiresAt", x."batchCode", x."id"
            """, nativeQuery = true)
    List<LoadableBatch> loadableBatches(@Param("productIds") List<UUID> productIds, @Param("dayEnd") Instant dayEnd);

    /** Issue #164 (L6): bowls of the batch's declared quantity not loaded yet. */
    @Query(value = "SELECT b.quantity - (SELECT count(*) FROM inventory_items i WHERE i.batch_id = b.id) FROM product_batches b WHERE b.id = :batchId",
            nativeQuery = true)
    long remaining(@Param("batchId") UUID batchId);

    @Query(value = """
            SELECT id FROM alerts WHERE machine_id = :machineId AND slot_id IN (:slotIds) AND status <> 'RESOLVED'
              AND type IN ('LOW_STOCK', 'PRODUCT_EXPIRING', 'PRODUCT_EXPIRED')""", nativeQuery = true)
    List<UUID> openStockAlerts(@Param("machineId") UUID machineId, @Param("slotIds") List<UUID> slotIds);

    /** Physical bowls of a slot whose batch expires later than {@code expiresAt}: a new batch loaded on top would be trapped behind them. */
    interface Blocking {
        UUID getId(); Instant getExpiresAt();
    }

    @Query(value = """
            SELECT i.id AS "id", b.expires_at AS "expiresAt" FROM inventory_items i JOIN product_batches b ON b.id = i.batch_id
            WHERE i.slot_id = :slotId AND i.status IN ('AVAILABLE', 'RESERVED', 'EXPIRED', 'DISPENSE_FAILED') AND b.expires_at > :expiresAt
            ORDER BY i.loaded_at, i.id""", nativeQuery = true)
    List<Blocking> laterExpiring(@Param("slotId") UUID slotId, @Param("expiresAt") Instant expiresAt);

    /** Maintenance commands linked to the work order (#64), for the restock view and the completion summary. */
    interface LinkedCommand {
        UUID getId(); String getCommandCode(); String getOperation(); String getStatus(); String getReason(); Integer getRemovedCount();
        String getReconciliationOutcome(); String getSlotCode(); Instant getCreatedAt();
    }

    @Query(value = """
            SELECT c.id AS "id", c.command_code AS "commandCode", c.operation AS "operation", c.status AS "status", c.reason AS "reason",
                   c.removed_count AS "removedCount", c.reconciliation_outcome AS "reconciliationOutcome", s.slot_code AS "slotCode", c.created_at AS "createdAt"
            FROM maintenance_commands c LEFT JOIN machine_slots s ON s.id = c.slot_id
            WHERE c.work_order_id = :workOrderId ORDER BY c.created_at, c.id""", nativeQuery = true)
    List<LinkedCommand> linkedCommands(@Param("workOrderId") UUID workOrderId);

    /** Issue #125: bowls taken out through task results under the work order. */
    interface TaskResult {
        String getType(); String getReasonHint(); Integer getReportedCount();
    }

    @Query(value = "SELECT type AS \"type\", reason_hint AS \"reasonHint\", reported_count AS \"reportedCount\" FROM work_order_tasks "
            + "WHERE work_order_id = :workOrderId AND reported_count > 0", nativeQuery = true)
    List<TaskResult> taskResults(@Param("workOrderId") UUID workOrderId);
}
