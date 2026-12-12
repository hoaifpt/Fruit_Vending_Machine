package com.fruitmachine.backend.customerreport.repository;

import com.fruitmachine.backend.customerreport.entity.CustomerReportPhoto;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CustomerReportPhotoRepository extends JpaRepository<CustomerReportPhoto, UUID> {
    interface PhotoInfo {
        UUID getId();

        UUID getReportId();

        String getContentType();

        int getSizeBytes();

        /** Issue #80: private thumbnail blob; null for rows still stored in the database. */
        String getThumbnailBlobName();

        /** Private blob of the full photo; null for rows still stored in the database. */
        String getBlobName();
    }

    /** Metadata only: the image bytes are loaded by the photo endpoint alone. */
    @Query("select p.id as id, p.reportId as reportId, p.contentType as contentType, p.sizeBytes as sizeBytes, m.thumbnailBlobName as thumbnailBlobName,"
            + " m.blobName as blobName from CustomerReportPhoto p left join MediaFile m on m.id = p.mediaId"
            + " where p.reportId in :reportIds order by p.createdAt, p.id")
    List<PhotoInfo> findInfoByReportIds(@Param("reportIds") java.util.Collection<UUID> reportIds);

    Optional<CustomerReportPhoto> findByIdAndReportId(UUID id, UUID reportId);

    /** Issue #80: rows still holding their bytes, in id order after {@code after} (resumable move). */
    @Query("select p.id from CustomerReportPhoto p where p.mediaId is null and p.data is not null and p.id > :after order by p.id")
    List<UUID> findLegacyIdsAfter(@Param("after") UUID after, org.springframework.data.domain.Limit limit);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from CustomerReportPhoto p where p.id = :id")
    Optional<CustomerReportPhoto> findForUpdateById(@Param("id") UUID id);
}
