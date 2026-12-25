package com.fruitmachine.backend.auth.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Issue #160: five failures block a key for the window, counted from the last failure. */
class LoginAttemptLimiterTest {
    static final Instant NOW = Instant.parse("2026-12-25T03:00:00Z");
    static final Duration WINDOW = Duration.ofMinutes(15);
    final Clock clock = mock(Clock.class);
    final LoginAttemptLimiter limiter = new LoginAttemptLimiter(clock);

    void at(long seconds) {
        when(clock.instant()).thenReturn(NOW.plusSeconds(seconds));
    }

    boolean fail(int times) {
        boolean blocked = false;
        for (int i = 0; i < times; i++) blocked = limiter.failed("a", 5, WINDOW);
        return blocked;
    }

    @ParameterizedTest
    @CsvSource({"4, false", "5, true"})
    void theFifthFailureBlocks(int failures, boolean blocked) {
        at(0);
        assertThat(fail(failures)).isEqualTo(blocked);
        assertThat(limiter.blocked("a").isPresent()).isEqualTo(blocked);
        assertThat(limiter.blocked("b")).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"0, 900", "899, 1", "900, 0"})
    void theBlockLastsTheWholeWindow(long later, long waitSeconds) {
        at(0);
        fail(5);
        at(later);
        assertThat(limiter.blocked("a").map(Duration::toSeconds).orElse(0L)).isEqualTo(waitSeconds);
    }

    @Test
    void failuresOlderThanTheWindowAreForgotten() {
        at(0);
        fail(4);
        at(900);
        assertThat(fail(1)).isFalse();
        assertThat(limiter.blocked("a")).isEmpty();
    }

    @Test
    void aSuccessfulLoginStartsTheCountAgain() {
        at(0);
        fail(4);
        limiter.clear("a");
        assertThat(fail(4)).isFalse();
    }
}
