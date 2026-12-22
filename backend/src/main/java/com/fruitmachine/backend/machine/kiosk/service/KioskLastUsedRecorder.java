package com.fruitmachine.backend.machine.kiosk.service;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Issue #78: kiosk_credentials.last_used_at, written at most once per minute per credential, on a background thread after a
 * successful kiosk authentication. Never part of the request's transaction and never fails a request.
 */
@Slf4j
@Component
public class KioskLastUsedRecorder {
    static final Duration THROTTLE = Duration.ofSeconds(60);
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final Map<UUID, Instant> lastWrite = new ConcurrentHashMap<>();
    private final ExecutorService writer = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "kiosk-last-used");
        thread.setDaemon(true);
        return thread;
    });

    public KioskLastUsedRecorder(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public void touch(UUID credentialId) {
        try {
            Instant now = clock.instant();
            boolean[] due = {false};
            lastWrite.compute(credentialId, (id, previous) -> {
                if (previous != null && Duration.between(previous, now).compareTo(THROTTLE) < 0) return previous;
                due[0] = true;
                return now;
            });
            if (due[0]) writer.execute(() -> write(credentialId, now));
        } catch (RuntimeException ex) {
            log.warn("Kiosk last-used bookkeeping skipped: {}", ex.getClass().getSimpleName());
        }
    }

    private void write(UUID credentialId, Instant at) {
        try {
            jdbc.update("UPDATE kiosk_credentials SET last_used_at = ? WHERE id = ? AND (last_used_at IS NULL OR last_used_at < ?)",
                    Timestamp.from(at), credentialId, Timestamp.from(at));
        } catch (RuntimeException ex) {
            log.warn("Kiosk last-used update failed for credential {}: {}", credentialId, ex.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void stop() {
        writer.shutdownNow();
    }
}
