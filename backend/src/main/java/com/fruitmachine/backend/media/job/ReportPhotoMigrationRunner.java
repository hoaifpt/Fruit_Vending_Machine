package com.fruitmachine.backend.media.job;

import com.fruitmachine.backend.customerreport.repository.CustomerReportPhotoRepository;
import com.fruitmachine.backend.media.config.MediaProperties;
import com.fruitmachine.backend.media.enums.MediaKind;
import com.fruitmachine.backend.media.service.ImageProcessor;
import com.fruitmachine.backend.media.service.MediaService;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Issue #80, one-off: moves customer report photos stored as BYTEA (issue #74) to the private container. Runs at startup only with
 * MEDIA_MIGRATE_REPORT_PHOTOS=true. Batches of 50 in id order, one transaction per photo (upload, media_files row, media_id set, data
 * NULL); rows that already have a media_id are skipped, so it is idempotent and resumable. Logs counts only.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReportPhotoMigrationRunner implements ApplicationRunner {
    static final int BATCH = 50;
    private final MediaProperties properties;
    private final CustomerReportPhotoRepository photos;
    private final ImageProcessor processor;
    private final MediaService media;
    private final TransactionTemplate transactions;

    public record Result(int moved, int skipped, int failed) {
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!properties.migrateReportPhotos()) return;
        log.info("Moving customer report photos from the database to blob storage");
        Result result = migrate();
        log.info("Customer report photo move finished: {} moved, {} skipped, {} failed", result.moved(), result.skipped(), result.failed());
    }

    public Result migrate() {
        int moved = 0, skipped = 0, failed = 0;
        UUID after = new UUID(0, 0);
        while (true) {
            List<UUID> ids = photos.findLegacyIdsAfter(after, Limit.of(BATCH));
            if (ids.isEmpty()) break;
            for (UUID id : ids) {
                try {
                    if (Boolean.TRUE.equals(transactions.execute(status -> moveOne(id)))) moved++;
                    else skipped++;
                } catch (RuntimeException ex) {
                    failed++;
                    log.warn("Moving customer report photo {} failed: {}", id, ex.getClass().getSimpleName());
                }
            }
            after = ids.get(ids.size() - 1);
            log.info("Customer report photo move: {} moved, {} skipped, {} failed so far", moved, skipped, failed);
        }
        return new Result(moved, skipped, failed);
    }

    private boolean moveOne(UUID id) {
        var photo = photos.findForUpdateById(id).orElse(null);
        if (photo == null || photo.getMediaId() != null || photo.getData() == null) return false;
        // The bytes were sanitized by issue #74; the shared pipeline adds the 1600 px bound and the thumbnail.
        var image = processor.process(photo.getData());
        var stored = media.store(MediaKind.CUSTOMER_REPORT_PHOTO, image, photo.getReportId(), null);
        photo.setMediaId(stored.getId());
        photo.setContentType(stored.getContentType());
        photo.setSizeBytes(stored.getSizeBytes());
        photo.setData(null);
        photos.flush();
        return true;
    }
}
