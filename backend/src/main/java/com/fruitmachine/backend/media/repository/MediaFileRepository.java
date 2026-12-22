package com.fruitmachine.backend.media.repository;

import com.fruitmachine.backend.media.entity.MediaFile;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MediaFileRepository extends JpaRepository<MediaFile, UUID> {
    /** Soft-deleted before the cutoff and whose blobs still exist. */
    @Query("select m.id from MediaFile m where m.deletedAt is not null and m.deletedAt < :cutoff and m.purgedAt is null order by m.deletedAt, m.id")
    List<UUID> findPurgeable(@Param("cutoff") Instant cutoff, Limit limit);

    @Query("select m.blobName from MediaFile m where m.container = :container")
    List<String> findBlobNames(@Param("container") String container);

    @Query("select m.thumbnailBlobName from MediaFile m where m.container = :container and m.thumbnailBlobName is not null")
    List<String> findThumbnailBlobNames(@Param("container") String container);
}
