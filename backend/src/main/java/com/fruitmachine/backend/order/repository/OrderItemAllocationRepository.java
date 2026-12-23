package com.fruitmachine.backend.order.repository;

import com.fruitmachine.backend.order.entity.OrderItemAllocation;
import com.fruitmachine.backend.order.enums.AllocationStatus;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrderItemAllocationRepository extends JpaRepository<OrderItemAllocation, UUID> {
    /** Issue #197: a bowl thrown away: its live allocation (none for an unsold bowl) says so; the order keeps its status and its refund. */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @Query(value = "UPDATE order_item_allocations SET status = 'REMOVED', released_at = GREATEST(CAST(:at AS timestamptz), created_at), updated_at = GREATEST(now(), created_at)"
            + " WHERE inventory_item_id = :itemId AND status IN ('RESERVED', 'DISPENSED')", nativeQuery = true)
    int removeLiveOf(@Param("itemId") UUID itemId, @Param("at") java.time.Instant at);

    /** Issue #168: a jammed bowl put back for sale: its live allocation (RESERVED or DISPENSED) no longer holds it; the order keeps its refund. */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @Query(value = "UPDATE order_item_allocations SET status = 'RELEASED', released_at = GREATEST(CAST(:at AS timestamptz), created_at), updated_at = GREATEST(now(), created_at)"
            + " WHERE inventory_item_id = :itemId AND status IN ('RESERVED', 'DISPENSED')", nativeQuery = true)
    int releaseLiveOf(@Param("itemId") UUID itemId, @Param("at") java.time.Instant at);

    /** Sorted by inventory item so every release locks items in one global order. */
    @Query("select a from OrderItemAllocation a where a.orderItem.order.id = :orderId and a.status = :status order by a.inventoryItem.id")
    List<OrderItemAllocation> findByOrderIdAndStatus(@Param("orderId") UUID orderId, @Param("status") AllocationStatus status);

    @Query("""
            select a from OrderItemAllocation a join fetch a.orderItem oi join fetch a.inventoryItem i
            join fetch i.batch left join fetch i.slot
            where oi.order.id = :orderId order by a.createdAt, a.id
            """)
    List<OrderItemAllocation> findDetailsByOrderId(@Param("orderId") UUID orderId);
}
