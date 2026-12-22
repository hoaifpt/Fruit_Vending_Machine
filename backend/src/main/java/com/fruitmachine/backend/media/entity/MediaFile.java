package com.fruitmachine.backend.media.entity;

import com.fruitmachine.backend.media.enums.MediaKind;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.generator.EventType;
import org.hibernate.type.SqlTypes;

/**
 * Issue #80: one stored image (and its thumbnail) in Azure Blob Storage. The id is chosen before the upload because it is part of the
 * immutable blob name, so rows are persisted with EntityManager.persist. Never deleted: deleted_at, then purged_at once the blobs are gone.
 */
@Entity
@Table(name = "media_files")
@BatchSize(size = 100)
@Getter
@Setter
@NoArgsConstructor
public class MediaFile {
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "kind", length = 32, nullable = false, updatable = false)
    private MediaKind kind;

    @Column(name = "container", length = 16, nullable = false, updatable = false)
    private String container;

    @Column(name = "blob_name", length = 512, nullable = false, updatable = false)
    private String blobName;

    @Column(name = "content_type", length = 16, nullable = false, updatable = false)
    private String contentType;

    @Column(name = "size_bytes", nullable = false, updatable = false)
    private int sizeBytes;

    @Column(name = "width", nullable = false, updatable = false)
    private int width;

    @Column(name = "height", nullable = false, updatable = false)
    private int height;

    @Column(name = "sha256", length = 64, nullable = false, updatable = false)
    private String sha256;

    @Column(name = "thumbnail_blob_name", length = 512, updatable = false)
    private String thumbnailBlobName;

    @Column(name = "captured_at", columnDefinition = "timestamptz", updatable = false)
    private Instant capturedAt;

    @Column(name = "uploaded_by", updatable = false)
    private UUID uploadedBy;

    @Generated(event = EventType.INSERT)
    @Column(name = "created_at", nullable = false, insertable = false, updatable = false, columnDefinition = "timestamptz")
    private Instant createdAt;

    @Column(name = "deleted_at", columnDefinition = "timestamptz")
    private Instant deletedAt;

    @Column(name = "purged_at", columnDefinition = "timestamptz")
    private Instant purgedAt;

    public boolean isDeleted() {
        return deletedAt != null;
    }
}
