package com.fruitmachine.backend.workorder.task.repository;

import com.fruitmachine.backend.workorder.enums.WorkOrderStatus;
import com.fruitmachine.backend.workorder.task.entity.WorkOrderTask;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType;
import jakarta.persistence.LockModeType;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskStatus;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WorkOrderTaskRepository extends JpaRepository<WorkOrderTask, UUID> {
    @EntityGraph(attributePaths = {"slot", "doneBy", "createdBy"})
    @Query("select t from WorkOrderTask t join t.slot s where t.workOrderId = :workOrderId order by s.slotCode, t.type")
    List<WorkOrderTask> findByWorkOrder(@Param("workOrderId") UUID workOrderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from WorkOrderTask t where t.id = :id")
    Optional<WorkOrderTask> findForUpdateById(@Param("id") UUID id);

    /** Tasks of a work order on one slot, locked (scope resolution). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from WorkOrderTask t where t.workOrderId = :workOrderId and t.slotId = :slotId order by t.type")
    List<WorkOrderTask> findForUpdateByWorkOrderAndSlot(@Param("workOrderId") UUID workOrderId, @Param("slotId") UUID slotId);

    /** OPEN tasks of a slot in work orders of the given statuses, locked in id order (automatic completion). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select t from WorkOrderTask t where t.slotId = :slotId and t.status = com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskStatus.OPEN
              and t.workOrderId in (select w.id from WorkOrder w where w.status in :statuses) order by t.id""")
    List<WorkOrderTask> findOpenForUpdateBySlot(@Param("slotId") UUID slotId, @Param("statuses") Collection<WorkOrderStatus> statuses);

    boolean existsByWorkOrderId(UUID workOrderId);

    boolean existsByWorkOrderIdAndSlotIdAndType(UUID workOrderId, UUID slotId, WorkOrderTaskType type);

    boolean existsByWorkOrderIdAndSlotIdAndTypeAndStatusIn(UUID workOrderId, UUID slotId, WorkOrderTaskType type, Collection<WorkOrderTaskStatus> statuses);

    /** Issue #146: the most a restock line of the work order still has to load into the slot; null without a line. */
    @Query(value = "SELECT max(planned_quantity - loaded_quantity) FROM restock_lines WHERE work_order_id = :workOrderId AND slot_id = :slotId", nativeQuery = true)
    Integer maxRemainingPlanned(@Param("workOrderId") UUID workOrderId, @Param("slotId") UUID slotId);

    interface Summary {
        UUID getWorkOrderId(); long getOpenCount(); long getDoneCount(); long getSkippedCount();
    }

    @Query("""
            select t.workOrderId as workOrderId,
                   sum(case when t.status = com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskStatus.OPEN then 1 else 0 end) as openCount,
                   sum(case when t.status = com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskStatus.DONE then 1 else 0 end) as doneCount,
                   sum(case when t.status = com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskStatus.SKIPPED then 1 else 0 end) as skippedCount
            from WorkOrderTask t where t.workOrderId in :ids group by t.workOrderId""")
    List<Summary> summarize(@Param("ids") Collection<UUID> workOrderIds);

    /** Bowls of a slot by task scope: expired (status EXPIRED, or AVAILABLE past the batch expiry), DISPENSE_FAILED, physical. */
    interface SlotCounts {
        long getExpired(); long getJammed(); long getPhysical(); long getReserved(); long getBlocked();
    }

    @Query(value = """
            SELECT count(*) FILTER (WHERE i.status = 'EXPIRED' OR (i.status = 'AVAILABLE' AND b.expires_at <= :now)) AS "expired",
                   count(*) FILTER (WHERE i.status = 'DISPENSE_FAILED') AS "jammed",
                   count(*) AS "physical",
                   count(*) FILTER (WHERE i.status = 'RESERVED') AS "reserved",
                   count(*) FILTER (WHERE b.sale_blocked) AS "blocked"
            FROM inventory_items i JOIN product_batches b ON b.id = i.batch_id
            WHERE i.slot_id = :slotId AND i.status IN ('AVAILABLE', 'RESERVED', 'EXPIRED', 'DISPENSE_FAILED')""", nativeQuery = true)
    SlotCounts countSlot(@Param("slotId") UUID slotId, @Param("now") java.time.Instant now);

    /** A RESTOCK line of the work order plans this slot (the refill gate may then be opened for loading without a task). */
    @Query(value = "SELECT EXISTS (SELECT 1 FROM restock_lines WHERE work_order_id = :workOrderId AND slot_id = :slotId)", nativeQuery = true)
    boolean hasRestockLine(@Param("workOrderId") UUID workOrderId, @Param("slotId") UUID slotId);

    /** Issue #118: every restock line of the work order on this slot is loaded as planned; false without a line. */
    @Query(value = "SELECT coalesce(bool_and(loaded_quantity >= planned_quantity), FALSE) FROM restock_lines WHERE work_order_id = :workOrderId AND slot_id = :slotId",
            nativeQuery = true)
    boolean restockLinesLoaded(@Param("workOrderId") UUID workOrderId, @Param("slotId") UUID slotId);

    /** A command or a manual removal refers to the task (it can then no longer be deleted). */
    @Query(value = """
            SELECT EXISTS (SELECT 1 FROM maintenance_commands WHERE task_id = :taskId)
                OR EXISTS (SELECT 1 FROM inventory_transactions WHERE reference_id = :taskId)""", nativeQuery = true)
    boolean isReferenced(@Param("taskId") UUID taskId);
}
