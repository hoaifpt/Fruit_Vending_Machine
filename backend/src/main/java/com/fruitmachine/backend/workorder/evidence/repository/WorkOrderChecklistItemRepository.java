package com.fruitmachine.backend.workorder.evidence.repository;

import com.fruitmachine.backend.workorder.evidence.entity.WorkOrderChecklistItem;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WorkOrderChecklistItemRepository extends JpaRepository<WorkOrderChecklistItem, UUID> {
    @Query("select i from WorkOrderChecklistItem i left join fetch i.checkedBy where i.workOrderId in :workOrderIds order by i.workOrderId, i.position")
    List<WorkOrderChecklistItem> findByWorkOrderIds(@Param("workOrderIds") Collection<UUID> workOrderIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from WorkOrderChecklistItem i where i.id = :id and i.workOrderId = :workOrderId")
    Optional<WorkOrderChecklistItem> findForUpdate(@Param("id") UUID id, @Param("workOrderId") UUID workOrderId);

    boolean existsByIdAndWorkOrderId(UUID id, UUID workOrderId);

    /** Issue #164. */
    boolean existsByWorkOrderId(UUID workOrderId);

    @Modifying(flushAutomatically = true)
    @Query("delete from WorkOrderChecklistItem i where i.workOrderId = :workOrderId")
    int deleteByWorkOrder(@Param("workOrderId") UUID workOrderId);
}
