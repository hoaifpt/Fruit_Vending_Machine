package com.fruitmachine.backend.machine.kiosk;

import com.fruitmachine.backend.machine.kiosk.service.KioskLastUsedRecorder;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/** Issue #78: last_used_at bookkeeping is throttled and its failures never reach the request. */
class KioskLastUsedRecorderTest {

    @Test
    void aFailingUpdateNeverThrowsAndWritesAreThrottled() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch attempted = new CountDownLatch(2);
        JdbcTemplate failing = new JdbcTemplate() {
            @Override
            public int update(String sql, Object... args) {
                calls.incrementAndGet();
                attempted.countDown();
                throw new DataAccessResourceFailureException("database down");
            }
        };
        var now = new java.util.concurrent.atomic.AtomicReference<>(Instant.parse("2026-12-02T03:00:00Z"));
        Clock clock = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        var recorder = new KioskLastUsedRecorder(failing, clock);
        UUID credential = UUID.randomUUID();
        assertThatCode(() -> recorder.touch(credential)).doesNotThrowAnyException();
        assertThatCode(() -> recorder.touch(credential)).doesNotThrowAnyException(); // within the minute: no second write
        now.set(now.get().plusSeconds(61));
        assertThatCode(() -> recorder.touch(credential)).doesNotThrowAnyException();
        assertThat(attempted.await(5, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(200);
        assertThat(calls.get()).isEqualTo(2);
    }
}
