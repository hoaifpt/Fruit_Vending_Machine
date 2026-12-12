package com.fruitmachine.backend.order.repository;

import com.fruitmachine.backend.order.entity.Order;
import com.fruitmachine.backend.order.enums.OrderStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrderRepository extends JpaRepository<Order, UUID>, JpaSpecificationExecutor<Order> {
    boolean existsByOrderCode(String orderCode);

    /** Issue #78: unexpired PENDING_PAYMENT orders of a machine, oldest first (the one-open-order limit). */
    @Query("select o from Order o where o.machine.id = :machineId and o.status = com.fruitmachine.backend.order.enums.OrderStatus.PENDING_PAYMENT"
            + " and (o.expiresAt is null or o.expiresAt > :now) order by o.createdAt, o.id")
    List<Order> findOpenPendingByMachineId(@Param("machineId") UUID machineId, @Param("now") java.time.Instant now);

    /** Issue #78: the machine's newest order in PENDING_PAYMENT, PAID or DISPENSING (kiosk resume). */
    @EntityGraph(attributePaths = {"items", "items.product"})
    Optional<Order> findFirstByMachineIdAndStatusInOrderByCreatedAtDescIdDesc(UUID machineId, java.util.Collection<com.fruitmachine.backend.order.enums.OrderStatus> statuses);

    /** Issue #113: an order of one machine (kiosk report link). */
    Optional<Order> findByIdAndMachineId(UUID id, UUID machineId);

    /** Issue #113: the order of a public report link. */
    @EntityGraph(attributePaths = {"machine", "items", "items.product"})
    Optional<Order> findByReportToken(String reportToken);

    /** Issue #66: a customer order of the machine in one of these states (work orders wait for it). */
    boolean existsByMachineIdAndStatusIn(UUID machineId, java.util.Collection<com.fruitmachine.backend.order.enums.OrderStatus> statuses);

    /** To-one graph only: collections are never fetched while paging. */
    @Override
    @EntityGraph(attributePaths = {"machine", "deliveredManuallyBy"})
    Page<Order> findAll(Specification<Order> specification, Pageable pageable);

    @EntityGraph(attributePaths = {"machine", "items", "items.product", "deliveredManuallyBy"})
    Optional<Order> findWithDetailsById(UUID id);

    @EntityGraph(attributePaths = {"items", "items.product"})
    Optional<Order> findWithItemsByIdAndMachineId(UUID id, UUID machineId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.id = :id")
    Optional<Order> findForUpdateById(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.id = :id and o.machine.id = :machineId")
    Optional<Order> findForUpdateByIdAndMachineId(@Param("id") UUID id, @Param("machineId") UUID machineId);

    @Query("select o.id from Order o where o.status = :status and o.expiresAt <= :now order by o.expiresAt, o.id")
    List<UUID> findExpiredIds(@Param("status") OrderStatus status, @Param("now") Instant now, Pageable limit);
}
