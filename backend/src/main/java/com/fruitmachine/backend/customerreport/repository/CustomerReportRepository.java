package com.fruitmachine.backend.customerreport.repository;

import com.fruitmachine.backend.customerreport.entity.CustomerReport;
import com.fruitmachine.backend.customerreport.enums.ReportStatus;
import jakarta.persistence.LockModeType;
import java.util.Collection;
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

public interface CustomerReportRepository extends JpaRepository<CustomerReport, UUID>, JpaSpecificationExecutor<CustomerReport> {
    boolean existsByCode(String code);

    /** To-one graph only, so paging stays in the database. */
    @Override
    @EntityGraph(attributePaths = {"machine", "workOrder"})
    Page<CustomerReport> findAll(Specification<CustomerReport> specification, Pageable pageable);

    @EntityGraph(attributePaths = {"machine", "workOrder", "workOrder.assignee", "resolvedBy"})
    Optional<CustomerReport> findDetailsById(UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from CustomerReport r where r.id = :id")
    Optional<CustomerReport> findForUpdateById(@Param("id") UUID id);

    /** Set once, when the report is stored. */
    @Query("select r.workOrderId from CustomerReport r where r.id = :id")
    Optional<UUID> findWorkOrderIdById(@Param("id") UUID id);

    boolean existsByWorkOrderIdAndStatusIn(UUID workOrderId, Collection<ReportStatus> statuses);

    /** Issue #113: the submissions added to a report, oldest first. */
    List<CustomerReport> findByParentReportIdOrderByCreatedAtAscIdAsc(UUID parentReportId);

    interface FollowUpCount {
        UUID getParentId();

        long getTotal();
    }

    @Query("select r.parentReportId as parentId, count(r) as total from CustomerReport r where r.parentReportId in :ids group by r.parentReportId")
    List<FollowUpCount> countFollowUps(@Param("ids") Collection<UUID> ids);

    /** Issue #113: a follow-up came in. */
    @org.springframework.data.jpa.repository.Modifying
    @Query("update CustomerReport r set r.updatedAt = :now where r.id = :id")
    void touch(@Param("id") UUID id, @Param("now") java.time.Instant now);

    /** The open report of an order (at most one, uq_customer_reports_open_order), locked: a follow-up joins it, a recorded refund closes it. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from CustomerReport r where r.orderId = :orderId and r.parentReportId is null and r.status in :statuses order by r.id")
    List<CustomerReport> findForUpdateByOrderIdAndStatusIn(@Param("orderId") UUID orderId, @Param("statuses") Collection<ReportStatus> statuses);

    interface LinkedReport {
        UUID getWorkOrderId();

        UUID getId();

        String getCode();

        String getType();

        String getVerdict();

        String getStatus();
    }

    /** Reports of a page of work orders, one query (work order responses). */
    @Query(value = "SELECT work_order_id AS workOrderId, id, code, type, verdict, status FROM customer_reports"
            + " WHERE work_order_id IN (:ids) AND parent_report_id IS NULL ORDER BY created_at, id", nativeQuery = true)
    List<LinkedReport> findLinked(@Param("ids") Collection<UUID> workOrderIds);
}
