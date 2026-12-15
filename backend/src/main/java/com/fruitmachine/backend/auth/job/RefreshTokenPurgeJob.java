package com.fruitmachine.backend.auth.job;

import com.fruitmachine.backend.auth.repository.RefreshTokenRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Issue #141, daily: refresh tokens whose session ended more than 30 days ago are deleted; issue #143: reset links older than 7 days too. */
@Slf4j
@Component
@RequiredArgsConstructor
public class RefreshTokenPurgeJob {
    public static final Duration RETENTION = Duration.ofDays(30);

    private final RefreshTokenRepository tokens;
    private final com.fruitmachine.backend.auth.repository.PasswordResetTokenRepository resets;
    public static final Duration RESET_RETENTION = Duration.ofDays(7);

    /** @return how many tokens were deleted */
    @Transactional
    public int purge(Instant now) {
        int deleted = tokens.deleteExpiredBefore(now.minus(RETENTION));
        int links = resets.deleteCreatedBefore(now.minus(RESET_RETENTION));
        if (deleted > 0 || links > 0) log.info("{} expired refresh tokens and {} old reset links deleted", deleted, links);
        return deleted + links;
    }

    /** The schedule only; tests call {@link #purge} directly. */
    @Component
    @RequiredArgsConstructor
    @ConditionalOnProperty(name = "app.auth.refresh-purge.enabled", havingValue = "true", matchIfMissing = true)
    static class Tick {
        private final RefreshTokenPurgeJob job;
        private final Clock clock;

        @Scheduled(cron = "${app.auth.refresh-purge.cron:0 20 4 * * *}", zone = "${app.business-zone:Asia/Ho_Chi_Minh}")
        public void run() {
            try {
                job.purge(clock.instant());
            } catch (RuntimeException ex) {
                log.error("Expired refresh tokens could not be deleted: {}", ex.getClass().getSimpleName());
            }
        }
    }
}
