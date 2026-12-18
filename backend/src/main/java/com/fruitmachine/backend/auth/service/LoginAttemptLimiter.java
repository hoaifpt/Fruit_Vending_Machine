package com.fruitmachine.backend.auth.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Issue #160 (B3): failed logins per key (an email or a client address). Reaching the limit within the window blocks the key for one window
 * from that failure. In memory, one backend instance (a restart forgets the counts). Accounts are never LOCKED by this.
 */
@Component
public class LoginAttemptLimiter {
    private final Clock clock;
    private final Map<String, State> states = new ConcurrentHashMap<>();

    public LoginAttemptLimiter(Clock clock) {
        this.clock = clock;
    }

    private static final class State {
        final Deque<Instant> failures = new ArrayDeque<>();
        Instant blockedUntil;
    }

    /** How long the key is still blocked; empty when it may try. */
    public Optional<Duration> blocked(String key) {
        State state = states.get(key);
        if (state == null) return Optional.empty();
        Instant now = clock.instant();
        synchronized (state) {
            if (state.blockedUntil == null || !state.blockedUntil.isAfter(now)) return Optional.empty();
            Duration wait = Duration.between(now, state.blockedUntil);
            return Optional.of(wait.compareTo(Duration.ofSeconds(1)) < 0 ? Duration.ofSeconds(1) : wait);
        }
    }

    /** Records a failure; true when this failure reached the limit (the key is blocked from now for {@code window}). */
    public boolean failed(String key, int limit, Duration window) {
        Instant now = clock.instant();
        State state = states.computeIfAbsent(key, k -> new State());
        synchronized (state) {
            while (!state.failures.isEmpty() && !state.failures.peekFirst().isAfter(now.minus(window))) state.failures.pollFirst();
            state.failures.addLast(now);
            if (state.failures.size() >= limit) {
                state.failures.clear();
                state.blockedUntil = now.plus(window);
                return true;
            }
            return false;
        }
    }

    /** A successful login, or an Administrator's password reset: the key starts again. */
    public void clear(String key) {
        states.remove(key);
    }

    /** Tests only. */
    public void reset() {
        states.clear();
    }
}
