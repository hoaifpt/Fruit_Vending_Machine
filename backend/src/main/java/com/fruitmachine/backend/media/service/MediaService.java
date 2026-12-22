package com.fruitmachine.backend.media.service;

import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.media.config.MediaProperties;
import com.fruitmachine.backend.media.entity.MediaFile;
import com.fruitmachine.backend.media.enums.MediaKind;
import com.fruitmachine.backend.media.storage.MediaStorage;
import com.fruitmachine.backend.media.storage.MediaStorageUnavailableException;
import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

/**
 * Issue #80: stores images in blob storage behind one pipeline ({@link ImageProcessor}) and indexes them in media_files. Blob names are
 * immutable ({@code {folder}/{ownerId}/{mediaId}.jpg} and {@code ...-thumb.jpg}); a new upload is a new name. Uploads happen inside the
 * caller's transaction: when it rolls back, the uploaded blobs are deleted again.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MediaService {
    public static final String CATALOG_CACHE_CONTROL = "public, max-age=31536000, immutable";
    public static final String PRIVATE_CACHE_CONTROL = "private, no-store";

    private final MediaStorage storage;
    private final MediaProperties properties;
    private final ImageProcessor processor;
    private final EntityManager entityManager;
    private final Clock clock;

    /** Validates and processes an upload (no storage, no database): call it before taking row locks. */
    public ImageProcessor.ProcessedImage prepare(MultipartFile file, String field) {
        // Issue #147: each image rule has a code (see ImageProcessor.code).
        if (file == null || file.isEmpty()) throw BadRequestException.field(field, com.fruitmachine.backend.common.error.ErrorCode.REQUIRED, Map.of(), field + " is required");
        if (file.getSize() > ImageProcessor.MAX_INPUT_BYTES) {
            throw BadRequestException.field(field, com.fruitmachine.backend.common.error.ErrorCode.IMAGE_TOO_LARGE, Map.of("maxBytes", ImageProcessor.MAX_INPUT_BYTES),
                    "the image is larger than 10 MB");
        }
        try {
            return processor.process(file.getBytes());
        } catch (IOException ex) {
            throw BadRequestException.field(field, com.fruitmachine.backend.common.error.ErrorCode.IMAGE_TYPE_UNSUPPORTED, ImageProcessor.ALLOWED,
                    "the image could not be read");
        } catch (BadRequestException ex) {
            throw BadRequestException.field(field, ex.explicitCode() == null ? com.fruitmachine.backend.common.error.ErrorCode.INVALID_VALUE : ex.explicitCode(),
                    ex.params(), ex.getMessage());
        }
    }

    /**
     * Uploads the image and its thumbnail and persists the media_files row. Requires a transaction; a rollback deletes the blobs.
     *
     * @param ownerId product, machine, report or work order the image belongs to (blob folder)
     * @param uploadedBy the user, or null for a public customer / the system
     */
    public MediaFile store(MediaKind kind, ImageProcessor.ProcessedImage image, UUID ownerId, UUID uploadedBy) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("MediaService.store requires a transaction");
        }
        UUID id = UUID.randomUUID();
        String container = container(kind);
        String base = kind.folder() + "/" + ownerId + "/" + id;
        String blobName = base + "." + image.extension();
        String thumbnailName = base + "-thumb." + image.extension();
        String cacheControl = kind.catalog() ? CATALOG_CACHE_CONTROL : PRIVATE_CACHE_CONTROL;
        // Registered before the upload: a failed thumbnail upload or a later rollback removes whatever was written.
        TransactionSynchronizationManager.registerSynchronization(new DeleteOnRollback(container, List.of(blobName, thumbnailName)));
        storage.put(container, blobName, image.data(), image.contentType(), cacheControl);
        storage.put(container, thumbnailName, image.thumbnail(), image.contentType(), cacheControl);

        var media = new MediaFile();
        media.setId(id);
        media.setKind(kind);
        media.setContainer(container);
        media.setBlobName(blobName);
        media.setThumbnailBlobName(thumbnailName);
        media.setContentType(image.contentType());
        media.setSizeBytes(image.data().length);
        media.setWidth(image.width());
        media.setHeight(image.height());
        media.setSha256(image.sha256());
        media.setCapturedAt(image.capturedAt());
        media.setUploadedBy(uploadedBy);
        entityManager.persist(media);
        entityManager.flush();
        log.info("Stored {} media {} as {}/{}", kind, id, container, blobName);
        return media;
    }

    /** Marks the image deleted; the cleanup job removes its blobs after the retention. Idempotent. */
    public void softDelete(MediaFile media) {
        if (media != null && media.getDeletedAt() == null) media.setDeletedAt(clock.instant().truncatedTo(ChronoUnit.MICROS));
    }

    /** Public URL of a catalog image, or null for none / deleted. */
    public String publicUrl(MediaFile media) {
        return visibleCatalog(media) ? publicUrl(media.getBlobName()) : null;
    }

    public String thumbnailUrl(MediaFile media) {
        return visibleCatalog(media) && media.getThumbnailBlobName() != null ? publicUrl(media.getThumbnailBlobName()) : null;
    }

    public String publicUrl(String catalogBlobName) {
        return catalogBlobName == null ? null : storage.publicUrl(catalogBlobName).toString();
    }

    /** Short-lived read-only URL of a private image. Never log it: it carries a signature. */
    public String signedUrl(MediaFile media) {
        requirePrivate(media);
        return signedUrl(media.getBlobName());
    }

    public String signedThumbnailUrl(MediaFile media) {
        requirePrivate(media);
        return media.getThumbnailBlobName() == null ? null : signedUrl(media.getThumbnailBlobName());
    }

    public String signedUrl(String privateBlobName) {
        return privateBlobName == null ? null : storage.signedReadUrl(privateBlobName, properties.signedUrlTtl()).toString();
    }

    public String container(MediaKind kind) {
        return kind.catalog() ? properties.catalogContainer() : properties.privateContainer();
    }

    private static boolean visibleCatalog(MediaFile media) {
        return media != null && !media.isDeleted() && media.getKind().catalog();
    }

    private static void requirePrivate(MediaFile media) {
        if (media == null || media.getKind().catalog() || media.isDeleted()) throw new IllegalArgumentException("not a stored private image");
    }

    private final class DeleteOnRollback implements TransactionSynchronization {
        private final String container;
        private final List<String> blobNames;

        DeleteOnRollback(String container, List<String> blobNames) {
            this.container = container;
            this.blobNames = blobNames;
        }

        @Override
        public void afterCompletion(int status) {
            if (status != STATUS_ROLLED_BACK) return;
            for (String blobName : blobNames) {
                try {
                    storage.delete(container, blobName);
                    log.info("Deleted media blob {}/{} after rollback", container, blobName);
                } catch (MediaStorageUnavailableException ex) {
                    // Left for the orphan check of the cleanup job.
                    log.warn("Could not delete media blob {}/{} after rollback", container, blobName);
                }
            }
        }
    }
}
