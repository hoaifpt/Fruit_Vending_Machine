package com.fruitmachine.backend.workorder.evidence.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Page;
import com.fruitmachine.backend.workorder.evidence.entity.WorkOrderAttachment;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WorkOrderAttachmentRepository extends JpaRepository<WorkOrderAttachment, UUID> {
    /** Attachments not soft-deleted, oldest first, with their media and uploader. */
    @Query("""
            select a from WorkOrderAttachment a join fetch a.media join fetch a.uploadedBy
            where a.workOrderId = :workOrderId and a.deletedAt is null order by a.uploadedAt, a.id""")
    List<WorkOrderAttachment> findActive(@Param("workOrderId") UUID workOrderId);

    /** Issue #107: the same, one page in the requested order. */
    @Query(value = """
            select a from WorkOrderAttachment a join fetch a.media join fetch a.uploadedBy
            where a.workOrderId = :workOrderId and a.deletedAt is null""",
            countQuery = "select count(a) from WorkOrderAttachment a where a.workOrderId = :workOrderId and a.deletedAt is null")
    Page<WorkOrderAttachment> findActivePage(@Param("workOrderId") UUID workOrderId, Pageable pageable);

    @Query("select count(a) from WorkOrderAttachment a where a.workOrderId = :workOrderId and a.deletedAt is null")
    long countActive(@Param("workOrderId") UUID workOrderId);

    @Query("select a from WorkOrderAttachment a where a.id = :id and a.workOrderId = :workOrderId")
    Optional<WorkOrderAttachment> findByIdAndWorkOrderId(@Param("id") UUID id, @Param("workOrderId") UUID workOrderId);

    /** The earliest attachment of another work order holding the same stored image (deleted ones included: reuse stays suspicious). */
    @Query("""
            select a.id from WorkOrderAttachment a join a.media m
            where m.sha256 = :sha256 and a.workOrderId <> :workOrderId order by a.uploadedAt, a.id""")
    List<UUID> findDuplicates(@Param("sha256") String sha256, @Param("workOrderId") UUID workOrderId, Limit limit);

    interface AttachmentOwner {
        UUID getAttachmentId(); UUID getWorkOrderId(); String getWorkOrderCode();
    }

    @Query("""
            select a.id as attachmentId, w.id as workOrderId, w.code as workOrderCode
            from WorkOrderAttachment a, com.fruitmachine.backend.workorder.entity.WorkOrder w where w.id = a.workOrderId and a.id in :ids""")
    List<AttachmentOwner> findOwners(@Param("ids") Collection<UUID> ids);

    interface ChecklistPhotoCount {
        UUID getChecklistItemId(); long getCount();
    }

    @Query("""
            select a.checklistItemId as checklistItemId, count(a) as count from WorkOrderAttachment a
            where a.workOrderId in :workOrderIds and a.checklistItemId is not null and a.deletedAt is null group by a.checklistItemId""")
    List<ChecklistPhotoCount> countChecklistPhotos(@Param("workOrderIds") Collection<UUID> workOrderIds);
}
