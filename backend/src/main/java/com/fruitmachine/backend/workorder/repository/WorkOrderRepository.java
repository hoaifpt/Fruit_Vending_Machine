package com.fruitmachine.backend.workorder.repository;

import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.enums.WorkOrderPriority;
import com.fruitmachine.backend.workorder.enums.WorkOrderSource;
import com.fruitmachine.backend.workorder.enums.WorkOrderStatus;
import com.fruitmachine.backend.workorder.enums.WorkOrderType;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WorkOrderRepository extends JpaRepository<WorkOrder, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from WorkOrder w where w.id = :id")
    Optional<WorkOrder> findForUpdateById(@Param("id") UUID id);

    @Query("""
            select w from WorkOrder w join fetch w.machine left join fetch w.assignee left join fetch w.createdBy
            left join fetch w.completedBy left join fetch w.cancelledBy left join fetch w.maintenancePlan
            left join fetch w.submittedBy left join fetch w.reviewedBy where w.id = :id""")
    Optional<WorkOrder> findDetailsById(@Param("id") UUID id);

    /** Issue #164: work orders of a plan in these states. */
    @Query("select w from WorkOrder w where w.maintenancePlanId = :planId and w.status in :statuses order by w.createdAt, w.id")
    List<WorkOrder> findByPlanAndStatusIn(@Param("planId") UUID planId, @Param("statuses") Collection<WorkOrderStatus> statuses);

    /** Issue #162: work orders named on a page of notifications, with their assignee (one query). */
    @Query("select w from WorkOrder w left join fetch w.assignee where w.id in :ids")
    List<WorkOrder> findDetailsByIdIn(@Param("ids") java.util.Collection<UUID> ids);

    @Query("select w.machineId from WorkOrder w where w.id = :id")
    Optional<UUID> findMachineIdById(@Param("id") UUID id);

    boolean existsByCode(String code);

    boolean existsByMachineIdAndStatus(UUID machineId, WorkOrderStatus status);

    boolean existsByMachineIdAndStatusIn(UUID machineId, Collection<WorkOrderStatus> statuses);

    /** Issue #109: work orders still waiting for a review when the review step was removed. */
    @Query("select w.id from WorkOrder w where w.status = :status order by w.createdAt, w.id")
    List<UUID> findIdsByStatus(@Param("status") WorkOrderStatus status);

    /** Priority first (URGENT, HIGH, NORMAL, LOW), then due time (none last), then oldest first; every filter optional. */
    @Query(value = """
            select w from WorkOrder w join fetch w.machine left join fetch w.assignee left join fetch w.createdBy
            left join fetch w.completedBy left join fetch w.cancelledBy left join fetch w.maintenancePlan
            left join fetch w.submittedBy left join fetch w.reviewedBy
            where w.status in :statuses
              and (:planId is null or w.maintenancePlanId = :planId)
              and (:type is null or w.type = :type)
              and (:source is null or w.source = :source)
              and (:machineId is null or w.machineId = :machineId)
              and (:assigneeId is null or w.assignee.id = :assigneeId)
              and (:priority is null or w.priority = :priority)
              and (:overdue = false or (w.dueAt < :now and w.status in :unfinished))
              and w.createdAt >= :from and w.createdAt < :to
            order by case w.priority when com.fruitmachine.backend.workorder.enums.WorkOrderPriority.URGENT then 0
                                     when com.fruitmachine.backend.workorder.enums.WorkOrderPriority.HIGH then 1
                                     when com.fruitmachine.backend.workorder.enums.WorkOrderPriority.NORMAL then 2 else 3 end,
                     w.dueAt asc nulls last, w.createdAt, w.id""",
            countQuery = """
            select count(w) from WorkOrder w
            where w.status in :statuses
              and (:planId is null or w.maintenancePlanId = :planId)
              and (:type is null or w.type = :type)
              and (:source is null or w.source = :source)
              and (:machineId is null or w.machineId = :machineId)
              and (:assigneeId is null or w.assignee.id = :assigneeId)
              and (:priority is null or w.priority = :priority)
              and (:overdue = false or (w.dueAt < :now and w.status in :unfinished))
              and w.createdAt >= :from and w.createdAt < :to""")
    Page<WorkOrder> search(@Param("statuses") Collection<WorkOrderStatus> statuses, @Param("type") WorkOrderType type,
            @Param("source") WorkOrderSource source, @Param("machineId") UUID machineId, @Param("assigneeId") UUID assigneeId,
            @Param("priority") WorkOrderPriority priority, @Param("overdue") boolean overdue, @Param("now") Instant now,
            @Param("unfinished") Collection<WorkOrderStatus> unfinished, @Param("from") Instant from, @Param("to") Instant to,
            @Param("planId") UUID planId, Pageable pageable);

    /** Issue #70: the unfinished work order of each plan (at most one, unique index). */
    interface PlanWorkOrder {
        UUID getPlanId(); UUID getId(); String getCode(); String getStatus();
    }

    @Query(value = """
            SELECT maintenance_plan_id AS "planId", id AS "id", code AS "code", status AS "status" FROM work_orders
            WHERE maintenance_plan_id IN (:planIds) AND status IN ('OPEN', 'ASSIGNED', 'ACCEPTED', 'IN_PROGRESS', 'PENDING_REVIEW')""", nativeQuery = true)
    List<PlanWorkOrder> findUnfinishedByPlanIds(@Param("planIds") Collection<UUID> planIds);

    boolean existsByMaintenancePlanIdAndStatusIn(UUID maintenancePlanId, Collection<WorkOrderStatus> statuses);

    boolean existsByMaintenancePlanIdAndScheduledFor(UUID maintenancePlanId, java.time.LocalDate scheduledFor);

    /** Issue #136: the machines of the work orders assigned to a user in the given statuses. */
    @Query("select distinct w.machineId from WorkOrder w where w.assignee.id = :userId and w.status in :statuses")
    List<UUID> findMachineIdsByAssigneeAndStatusIn(@Param("userId") UUID userId, @Param("statuses") Collection<WorkOrderStatus> statuses);

    /** Issue #134: a work order of the occurrence that holds it (not CANCELLED) / one that was cancelled. */
    boolean existsByMaintenancePlanIdAndScheduledForAndStatusNot(UUID maintenancePlanId, java.time.LocalDate scheduledFor, WorkOrderStatus status);

    boolean existsByMaintenancePlanIdAndScheduledForAndStatus(UUID maintenancePlanId, java.time.LocalDate scheduledFor, WorkOrderStatus status);

    /** Issue #106: assigned work orders due in [from, until], for the due-soon notification. */
    @Query("select w from WorkOrder w where w.status in :statuses and w.assignee is not null and w.dueAt >= :from and w.dueAt <= :until")
    List<WorkOrder> findDueSoon(@Param("from") java.time.Instant from, @Param("until") java.time.Instant until,
            @Param("statuses") Collection<WorkOrderStatus> statuses);

    /** Issue #106: work orders being done on a machine (their assignees are told about its CRITICAL alerts). */
    @Query("select w from WorkOrder w join fetch w.assignee where w.machineId = :machineId and w.status = :status")
    List<WorkOrder> findByMachineIdAndStatusAndAssigneeNotNull(@Param("machineId") UUID machineId, @Param("status") WorkOrderStatus status);

    /** Issue #110: unfinished work orders of one type on a machine that somebody has (their assignees are told about its low stock). */
    @Query("select w from WorkOrder w join fetch w.assignee where w.machineId = :machineId and w.type = :type and w.status in :statuses order by w.createdAt, w.id")
    List<WorkOrder> findByMachineIdAndTypeAndStatusInAndAssigneeNotNull(@Param("machineId") UUID machineId,
            @Param("type") com.fruitmachine.backend.workorder.enums.WorkOrderType type, @Param("statuses") Collection<WorkOrderStatus> statuses);

    /** Issue #101: the occurrence's own work order is still unfinished (generated, being worked on). */
    boolean existsByMaintenancePlanIdAndScheduledForAndStatusIn(UUID maintenancePlanId, java.time.LocalDate scheduledFor, Collection<WorkOrderStatus> statuses);

    @Query(value = "select w from WorkOrder w left join fetch w.assignee where w.maintenancePlanId = :planId",
            countQuery = "select count(w) from WorkOrder w where w.maintenancePlanId = :planId")
    Page<WorkOrder> findByPlan(@Param("planId") UUID planId, Pageable pageable);

    /** Open alert work orders of a machine (oldest first): where a new machine-stopping alert is linked instead of a second work order. */
    @Query("select w from WorkOrder w where w.machineId = :machineId and w.type in :types and w.source = :source and w.status in :statuses"
            + " order by w.createdAt, w.id")
    List<WorkOrder> findOpenForMachine(@Param("machineId") UUID machineId, @Param("types") Collection<WorkOrderType> types,
            @Param("source") WorkOrderSource source, @Param("statuses") Collection<WorkOrderStatus> statuses);

    @Query("select w.id from WorkOrder w where w.dueAt < :now and w.status in :unfinished and w.overdueNotifiedAt is null order by w.dueAt, w.id")
    List<UUID> findOverdueIds(@Param("now") Instant now, @Param("unfinished") Collection<WorkOrderStatus> unfinished, Pageable limit);

    /** ACTIVE users who may execute work orders (a valid assignee). */
    @Query(value = """
            SELECT EXISTS (SELECT 1 FROM users u JOIN user_roles ur ON ur.user_id = u.id JOIN role_permissions rp ON rp.role_id = ur.role_id
                           JOIN permissions p ON p.id = rp.permission_id
                           WHERE u.id = :userId AND u.status = 'ACTIVE' AND p.code = 'WORK_ORDER_EXECUTE')""", nativeQuery = true)
    boolean canExecute(@Param("userId") UUID userId);

    /** Issue #89: which of these users hold the permission (through any role), whatever their status. */
    @Query(value = """
            SELECT DISTINCT ur.user_id FROM user_roles ur JOIN role_permissions rp ON rp.role_id = ur.role_id
            JOIN permissions p ON p.id = rp.permission_id WHERE ur.user_id IN (:userIds) AND p.code = :code""", nativeQuery = true)
    List<UUID> findUsersHolding(@Param("userIds") Collection<UUID> userIds, @Param("code") String code);
}
