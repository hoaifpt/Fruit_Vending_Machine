package com.fruitmachine.backend.inventory.repository;

import com.fruitmachine.backend.inventory.entity.InventoryItem;
import com.fruitmachine.backend.inventory.enums.InventoryStatus;
import com.fruitmachine.backend.product.enums.ProductStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.*;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface InventoryItemRepository extends JpaRepository<InventoryItem, UUID>, JpaSpecificationExecutor<InventoryItem> {
    @Override @EntityGraph(attributePaths = {"batch", "batch.product", "slot", "slot.machine"})
    Page<InventoryItem> findAll(Specification<InventoryItem> specification, Pageable pageable);
    @Override @EntityGraph(attributePaths = {"batch", "batch.product", "slot", "slot.machine"})
    Optional<InventoryItem> findById(UUID id);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select i from InventoryItem i where i.id = :id")
    Optional<InventoryItem> findForUpdateById(@Param("id") UUID id);
    @Query("select i.slotId from InventoryItem i where i.id = :id")
    UUID findSlotIdById(@Param("id") UUID id);
    interface CatalogRow {
        UUID getProductId(); String getSku(); String getName(); String getDescription();
        java.math.BigDecimal getOriginalPrice(); java.math.BigDecimal getPrice(); Integer getDiscountPercent(); String getDiscountReason();
        String getImageUrl(); String getImageBlobName(); String getThumbnailBlobName(); Long getAvailableQuantity();
    }
    /**
     * Products that can be dispensed now, as one aggregate statement (nothing is counted in Java). A slot's head is its
     * physically present bowl (AVAILABLE, RESERVED, EXPIRED, DISPENSE_FAILED) with the earliest loaded_at, tie-break id;
     * a slot sells a product only when that head is an AVAILABLE bowl of the product outliving the hold deadline in an
     * ACTIVE slot with a bowl in the selling position, while every gate of the machine is closed (issue #118). Issue #114: a bowl of a batch taken off sale is never sold; at the head it blocks its column like an expired one.
     * availableQuantity counts AVAILABLE, unexpired bowls of the product in exactly those slots.
     *
     * <p>Issue #61: price is the price of the bowl that would be reserved now, the FEFO head among the sellable heads in the
     * same order as {@code findSellableHeadId} (head expiry, head loaded_at, slot code, slot id). The discount applies when that
     * head's batch expires in [dayStart, dayEnd) and the setting is enabled: floor(price x (100 - percent) / 100), the rule of
     * NearExpiryPricingService (a test asserts both agree).
     */
    @Query(value = """
        with heads as (
            select distinct on (i.slot_id) i.slot_id, i.status, i.batch_id, i.loaded_at
            from inventory_items i join machine_slots s on s.id = i.slot_id
            where s.machine_id = :machineId and i.status in ('AVAILABLE', 'RESERVED', 'EXPIRED', 'DISPENSE_FAILED')
            order by i.slot_id, i.loaded_at, i.id
        ), sellable as (
            select h.slot_id, hb.product_id, hb.expires_at as head_expires_at, h.loaded_at, s.slot_code
            from heads h join product_batches hb on hb.id = h.batch_id join machine_slots s on s.id = h.slot_id
            where h.status = 'AVAILABLE' and not hb.sale_blocked and hb.expires_at > :holdDeadline and s.status = 'ACTIVE' and s.head_ready and not exists (select 1 from machine_slots g where g.machine_id = s.machine_id and (g.lower_open or g.upper_open))
        ), next_bowl as (
            select distinct on (x.product_id) x.product_id,
                   (cast(:enabled as boolean) and x.head_expires_at >= :dayStart and x.head_expires_at < :dayEnd) as eligible
            from sellable x
            order by x.product_id, x.head_expires_at, x.loaded_at, x.slot_code, x.slot_id
        ), stock as (
            select x.product_id, count(i.id) as available
            from sellable x
            join inventory_items i on i.slot_id = x.slot_id and i.status = 'AVAILABLE'
            join product_batches b on b.id = i.batch_id and b.product_id = x.product_id and b.expires_at > :holdDeadline and not b.sale_blocked
            group by x.product_id
        )
        select p.id as "productId", p.sku as "sku", p.name as "name", p.description as "description",
               p.price as "originalPrice",
               case when n.eligible then cast(floor(p.price * (100 - cast(:percent as integer)) / 100) as numeric(12,2)) else p.price end as "price",
               case when n.eligible then cast(:percent as integer) else 0 end as "discountPercent",
               case when n.eligible then 'NEAR_EXPIRY' else 'NONE' end as "discountReason",
               p.image_url as "imageUrl", m.blob_name as "imageBlobName", m.thumbnail_blob_name as "thumbnailBlobName",
               c.available as "availableQuantity"
        from next_bowl n
        join products p on p.id = n.product_id
        join stock c on c.product_id = n.product_id
        left join media_files m on m.id = p.image_media_id and m.deleted_at is null
        where p.status = 'ACTIVE'
        order by p.name, p.id
        """, nativeQuery = true)
    List<CatalogRow> findCatalog(@Param("machineId") UUID machineId, @Param("holdDeadline") Instant holdDeadline,
            @Param("enabled") boolean enabled, @Param("percent") int percent, @Param("dayStart") Instant dayStart, @Param("dayEnd") Instant dayEnd);

    /**
     * Slots of the machine that physically hold at least one bowl of the product (any present status). Unlocked
     * discovery only: the caller locks these slots and recomputes their heads under the lock.
     */
    @Query(value = """
        select distinct i.slot_id from inventory_items i
        join product_batches b on b.id = i.batch_id
        join machine_slots s on s.id = i.slot_id
        where s.machine_id = :machineId and b.product_id = :productId
          and i.status in ('AVAILABLE', 'RESERVED', 'EXPIRED', 'DISPENSE_FAILED')
        """, nativeQuery = true)
    List<UUID> findSlotIdsHoldingProduct(@Param("machineId") UUID machineId, @Param("productId") UUID productId);

    /**
     * The sellable head to reserve among the given (already locked) slots: per slot the earliest-loaded present bowl
     * (tie-break id), kept only if it is an AVAILABLE bowl of the product that outlives the hold deadline in an ACTIVE
     * slot of the machine. FEFO applies between heads only: head expiry, head loaded_at, slot_code, slot id.
     */
    @Query(value = """
        select h.id from (
            select distinct on (i.slot_id) i.id, i.slot_id, i.status, i.loaded_at, i.batch_id
            from inventory_items i
            where i.slot_id in (:slotIds) and i.status in ('AVAILABLE', 'RESERVED', 'EXPIRED', 'DISPENSE_FAILED')
            order by i.slot_id, i.loaded_at, i.id
        ) h
        join product_batches b on b.id = h.batch_id
        join machine_slots s on s.id = h.slot_id
        where h.status = 'AVAILABLE' and b.product_id = :productId and b.expires_at > :holdDeadline and not b.sale_blocked
          and s.status = 'ACTIVE' and s.head_ready and not exists (select 1 from machine_slots g where g.machine_id = s.machine_id and (g.lower_open or g.upper_open)) and s.machine_id = :machineId
        order by b.expires_at, h.loaded_at, s.slot_code, s.id
        limit 1
        """, nativeQuery = true)
    Optional<UUID> findSellableHeadId(@Param("machineId") UUID machineId, @Param("productId") UUID productId,
            @Param("slotIds") Collection<UUID> slotIds, @Param("holdDeadline") Instant holdDeadline);

    /** Present bowls of a slot in dispensing order; the first one is the head. */
    @Query("""
        select i from InventoryItem i join fetch i.batch
        where i.slotId = :slotId and i.status in :physical
        order by i.loadedAt, i.id
        """)
    List<InventoryItem> findHeadCandidates(@Param("slotId") UUID slotId, @Param("physical") Collection<InventoryStatus> physical, Pageable pageable);

    /**
     * Issue #158 (BE-3): RESERVED bowls of the slot that belong to no live order. Live = PENDING_PAYMENT not expired, or PAID / DISPENSING
     * with a dispense command in progress (PENDING, SENT, ACKNOWLEDGED).
     */
    @Query(value = """
            SELECT i.id FROM inventory_items i
             WHERE i.slot_id = :slotId AND i.status = 'RESERVED' AND NOT EXISTS (
                   SELECT 1 FROM order_item_allocations a JOIN order_items oi ON oi.id = a.order_item_id JOIN orders o ON o.id = oi.order_id
                    WHERE a.inventory_item_id = i.id AND a.status = 'RESERVED'
                      AND ((o.status = 'PENDING_PAYMENT' AND o.expires_at > :now)
                        OR (o.status IN ('PAID', 'DISPENSING') AND EXISTS (SELECT 1 FROM dispense_commands d
                                WHERE d.order_id = o.id AND d.status IN ('PENDING', 'SENT', 'ACKNOWLEDGED')))))
            """, nativeQuery = true)
    List<UUID> findOrphanReservedIds(@Param("slotId") UUID slotId, @Param("now") Instant now);

    /** Issue #64: bowls of a slot in the given states, locked in id order (closes). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from InventoryItem i where i.slotId = :slotId and i.status in :statuses order by i.id")
    List<InventoryItem> findForUpdateBySlotIdAndStatusInOrderById(@Param("slotId") UUID slotId, @Param("statuses") Collection<InventoryStatus> statuses);

    long countByBatchId(UUID batchId);

    /** DF-04: names of the other products whose bowls are still physically in the slot (a slot holds bowls of one product). */
    @Query("""
        select distinct p.name from InventoryItem i join i.batch b join b.product p
        where i.slotId = :slotId and i.status in :statuses and p.id <> :productId order by p.name
        """)
    List<String> findOtherProductNamesInSlot(@Param("slotId") UUID slotId, @Param("productId") UUID productId,
            @Param("statuses") Collection<InventoryStatus> statuses);
    long countBySlotIdAndStatusIn(UUID slotId, Collection<InventoryStatus> statuses);

    interface Counts {
        Long getOccupied(); Long getAvailable(); Long getExpired(); Long getReserved(); Long getActiveProductAvailable();
        Integer getCapacity();
        com.fruitmachine.backend.machine.enums.SlotStatus getSlotStatus();
        com.fruitmachine.backend.machine.enums.MachineStatus getMachineStatus();
    }
    @Query("""
        select coalesce(sum(case when i.status in :physical then 1 else 0 end),0) as occupied,
               coalesce(sum(case when i.status = :available and b.expiresAt > :now then 1 else 0 end),0) as available,
               coalesce(sum(case when i.status in :physical and (b.expiresAt <= :now or i.status = :expired) then 1 else 0 end),0) as expired,
               coalesce(sum(case when i.status = :reserved then 1 else 0 end),0) as reserved,
               coalesce(sum(case when i.status = :available and b.expiresAt > :now and p.status = :active and b.saleBlocked = false and s.headReady = true then 1 else 0 end),0) as activeProductAvailable,
               s.capacity as capacity, s.status as slotStatus, m.status as machineStatus
        from MachineSlot s join s.machine m left join InventoryItem i on i.slotId = s.id
        left join i.batch b left join b.product p where s.id = :slotId
        group by s.capacity, s.status, m.status
        """)
    Counts counts(@Param("slotId") UUID slotId, @Param("now") Instant now, @Param("physical") Collection<InventoryStatus> physical,
            @Param("available") InventoryStatus available, @Param("expired") InventoryStatus expired,
            @Param("reserved") InventoryStatus reserved, @Param("active") ProductStatus active);

    interface StockMapRow {
        String getMachineCode(); UUID getSlotId(); String getSlotCode(); String getSlotStatus(); Integer getCapacity(); Boolean getLowerOpen(); Boolean getUpperOpen(); Boolean getHeadReady();
        UUID getProductId(); String getProductName(); long getPresent(); long getAvailable(); long getReserved(); long getExpired(); long getDispenseFailed(); long getSellable();
        UUID getHeadId(); String getHeadStatus(); UUID getHeadProductId(); String getHeadProductName(); String getHeadBatchCode(); Instant getHeadExpiresAt();
        Integer getSlotThreshold(); Integer getMachineThreshold(); Integer getSystemThreshold(); Integer getRefillTarget(); long getLowStockSellable();
    }
    /**
     * Issue #107: every column of a machine with its present bowls per product and its head (the rule of {@link #findHeadCandidates}),
     * one row per column and product. Sellable follows {@link #counts}. No row: no such machine; one row without slot: no columns.
     * lowStockSellable is the count the LOW_STOCK alert compares (HealthCheckQueries): 0 unless the head can be sold until {@code holdDeadline}.
     */
    @Query(value = """
        with present as (
            select i.id, i.slot_id, i.status, i.loaded_at, b.batch_code, b.expires_at, b.sale_blocked, p.id as product_id, p.name as product_name, p.status as product_status
            from machine_slots s join inventory_items i on i.slot_id = s.id
            join product_batches b on b.id = i.batch_id join products p on p.id = b.product_id
            where s.machine_id = :machineId and i.status in ('AVAILABLE', 'RESERVED', 'EXPIRED', 'DISPENSE_FAILED')
        ), heads as (
            select distinct on (slot_id) * from present order by slot_id, loaded_at, id
        ), stock as (
            select slot_id, product_id, product_name, count(*) as present,
                   count(*) filter (where status = 'AVAILABLE') as available, count(*) filter (where status = 'RESERVED') as reserved,
                   count(*) filter (where status = 'EXPIRED') as expired, count(*) filter (where status = 'DISPENSE_FAILED') as dispense_failed,
                   count(*) filter (where status = 'AVAILABLE' and expires_at > :now and product_status = 'ACTIVE' and not sale_blocked) as sellable
            from present group by slot_id, product_id, product_name
        )
        select m.code as "machineCode", s.id as "slotId", s.slot_code as "slotCode", s.status as "slotStatus", s.capacity as "capacity",
               s.lower_open as "lowerOpen", s.upper_open as "upperOpen", s.head_ready as "headReady",
               k.product_id as "productId", k.product_name as "productName", coalesce(k.present, 0) as "present", coalesce(k.available, 0) as "available",
               coalesce(k.reserved, 0) as "reserved", coalesce(k.expired, 0) as "expired", coalesce(k.dispense_failed, 0) as "dispenseFailed",
               case when m.status = 'ACTIVE' and s.status = 'ACTIVE' and s.head_ready then coalesce(k.sellable, 0) else 0 end as "sellable",
               h.id as "headId", h.status as "headStatus", h.product_id as "headProductId", h.product_name as "headProductName",
               h.batch_code as "headBatchCode", h.expires_at as "headExpiresAt",
               s.low_stock_threshold as "slotThreshold", m.low_stock_threshold as "machineThreshold", s.refill_target as "refillTarget",
               (select default_low_stock_threshold from inventory_settings) as "systemThreshold",
               (select count(*) from present x where x.slot_id = s.id and s.status = 'ACTIVE' and h.status = 'AVAILABLE' and h.expires_at > :holdDeadline
                   and h.product_status = 'ACTIVE' and not h.sale_blocked and x.status = 'AVAILABLE' and x.product_id = h.product_id and x.expires_at > :holdDeadline
                   and not x.sale_blocked) as "lowStockSellable"
        from machines m left join machine_slots s on s.machine_id = m.id
        left join stock k on k.slot_id = s.id left join heads h on h.slot_id = s.id
        where m.id = :machineId
        order by s.slot_code, s.id, k.product_name, k.product_id
        """, nativeQuery = true)
    List<StockMapRow> findStockMap(@Param("machineId") UUID machineId, @Param("now") Instant now, @Param("holdDeadline") Instant holdDeadline);
}
