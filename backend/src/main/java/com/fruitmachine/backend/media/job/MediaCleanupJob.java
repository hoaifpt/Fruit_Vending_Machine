package com.fruitmachine.backend.media.job;

import com.fruitmachine.backend.media.config.MediaProperties;
import com.fruitmachine.backend.media.repository.MediaFileRepository;
import com.fruitmachine.backend.media.storage.MediaStorage;
import com.fruitmachine.backend.media.storage.MediaStorageUnavailableException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Issue #80, daily: blobs of images soft-deleted longer than the retention (7 days) are deleted, the row stays with purged_at for audit.
 * The orphan check only reports (WARN, count) blobs that have no media_files row; it never deletes them.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MediaCleanupJob {
    private static final int BATCH = 500;
    private final MediaFileRepository files;
    private final MediaStorage storage;
    private final MediaProperties properties;
    private final TransactionTemplate transactions;

    /** @return how many images had their blobs removed */
    public int purge(Instant now) {
        Instant cutoff = now.minus(properties.softDeleteRetention());
        int purged = 0;
        for (UUID id : files.findPurgeable(cutoff, Limit.of(BATCH))) {
            try {
                Boolean done = transactions.execute(status -> {
                    var media = files.findById(id).orElse(null);
                    if (media == null || media.getPurgedAt() != null) return false;
                    storage.delete(media.getContainer(), media.getBlobName());
                    if (media.getThumbnailBlobName() != null) storage.delete(media.getContainer(), media.getThumbnailBlobName());
                    media.setPurgedAt(now.truncatedTo(ChronoUnit.MICROS));
                    return true;
                });
                if (Boolean.TRUE.equals(done)) purged++;
            } catch (MediaStorageUnavailableException ex) {
                log.warn("Media cleanup stopped: storage unavailable; {} images purged in this run", purged);
                return purged;
            }
        }
        if (purged > 0) log.info("Media cleanup removed the blobs of {} soft-deleted images", purged);
        return purged;
    }

    /** @return blobs without a media_files row (catalog + private) */
    public int orphanCheck() {
        int orphans = 0;
        for (String container : new String[] {properties.catalogContainer(), properties.privateContainer()}) {
            var known = new HashSet<>(files.findBlobNames(container));
            known.addAll(files.findThumbnailBlobNames(container));
            int count = (int) storage.list(container).stream().filter(name -> !known.contains(name)).count();
            if (count > 0) log.warn("Media orphan check: {} blobs in container {} have no media_files row (not deleted)", count, container);
            orphans += count;
        }
        return orphans;
    }

    /** The schedule only; tests call {@link #purge} and {@link #orphanCheck} directly. */
    @Component
    @RequiredArgsConstructor
    @ConditionalOnProperty(name = "app.media.cleanup.enabled", havingValue = "true", matchIfMissing = true)
    static class Tick {
        private final MediaCleanupJob job;
        private final Clock clock;

        @Scheduled(cron = "${app.media.cleanup.cron:0 30 3 * * *}", zone = "${app.business-zone:Asia/Ho_Chi_Minh}")
        public void run() {
            try {
                job.purge(clock.instant());
                job.orphanCheck();
            } catch (RuntimeException ex) {
                log.warn("Media cleanup failed: {}", ex.getClass().getSimpleName());
            }
        }
    }
}
