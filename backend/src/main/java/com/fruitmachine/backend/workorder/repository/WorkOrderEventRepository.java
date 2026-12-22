package com.fruitmachine.backend.workorder.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Page;
import com.fruitmachine.backend.workorder.entity.WorkOrderEvent;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Append-only: save and read, no update or delete. */
public interface WorkOrderEventRepository extends Repository<WorkOrderEvent, UUID> {
    WorkOrderEvent save(WorkOrderEvent event);

    /** The whole history, oldest first, for the server's own reading (review view, resubmission). */
    @Query("select e from WorkOrderEvent e left join fetch e.actor where e.workOrderId = :id order by e.createdAt, e.id")
    java.util.List<WorkOrderEvent> findByWorkOrder(@Param("id") UUID workOrderId);

    /** Issue #107: one page of the history. */
    @Query(value = "select e from WorkOrderEvent e left join fetch e.actor where e.workOrderId = :id",
            countQuery = "select count(e) from WorkOrderEvent e where e.workOrderId = :id")
    Page<WorkOrderEvent> findPageByWorkOrder(@Param("id") UUID workOrderId, Pageable pageable);

    void flush();
}
