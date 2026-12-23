package com.fruitmachine.backend.realtime.websocket;

import com.fruitmachine.backend.realtime.config.RealtimeProperties;
import com.fruitmachine.backend.realtime.service.RealtimeStats;
import com.fruitmachine.backend.realtime.service.RealtimeWorkers;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.PingMessage;
import org.springframework.web.socket.TextMessage;

/**
 * The open connections (in memory, one backend instance), their limits, the heartbeat and the timeouts. A connection leaves the registry the
 * moment it is ended, whatever its socket does; the socket is closed on a virtual thread because closing may wait for a stuck send.
 */
@Slf4j
@RequiredArgsConstructor
public class RealtimeSessions implements SmartLifecycle {
    enum Bound { OK, TOO_MANY, GONE }

    private static final Duration TICK = Duration.ofMillis(250);
    private static final Duration LOG_EVERY = Duration.ofMinutes(5);

    private final RealtimeProperties properties;
    private final RealtimeWorkers workers;
    private final RealtimeStats stats;
    private final Clock clock;
    private final Map<String, RealtimeConnection> connections = new ConcurrentHashMap<>();
    private final AtomicLong endings = new AtomicLong();
    private volatile boolean running;

    // ---- registry ----

    /** @return false when the client already has too many unauthenticated connections, or the server is stopping */
    synchronized boolean open(RealtimeConnection connection) {
        long waiting = connections.values().stream().filter(c -> c.identity == null && c.clientIp.equals(connection.clientIp)).count();
        if (!running || waiting >= properties.pendingConnectionsPerIp()) return false;
        connections.put(connection.id(), connection);
        return true;
    }

    synchronized Bound bind(RealtimeConnection connection, RealtimeConnection.Identity identity) {
        if (!connections.containsKey(connection.id())) return Bound.GONE;
        int limit = identity instanceof RealtimeConnection.Kiosk ? properties.connectionsPerKiosk() : properties.connectionsPerUser();
        if (connection.identity == null && connections.values().stream().filter(c -> c.identity != null && c.identity.sameHolder(identity)).count() >= limit)
            return Bound.TOO_MANY;
        connection.identity = identity;
        return Bound.OK;
    }

    void remove(RealtimeConnection connection) {
        connections.remove(connection.id(), connection);
        connection.markReady();
    }

    public List<RealtimeConnection> authenticated() {
        var now = clock.instant();
        return connections.values().stream().filter(c -> {
            var who = c.identity;
            return who != null && !who.expiredAt(now);
        }).toList();
    }

    public int count() {
        return connections.size();
    }

    // ---- ending ----

    /** Changes with every {@link #endUser}, {@link #endReplaced} and {@link #endKiosk}: an AUTH that read the account or key before the change and is bound after it has to check again. */
    long endings() {
        return endings.get();
    }

    public void endUser(UUID userId) {
        endAll(who -> who instanceof RealtimeConnection.User user && user.userId().equals(userId), RealtimeCloseStatus.UNAUTHENTICATED);
    }

    /** Issue #200: only the connections of these login sessions. */
    public void endReplaced(Set<UUID> sessionIds) {
        endAll(who -> who instanceof RealtimeConnection.User user && user.sessionId() != null && sessionIds.contains(user.sessionId()),
                RealtimeCloseStatus.SESSION_REPLACED);
    }

    public void endKiosk(UUID credentialId) {
        endAll(who -> who instanceof RealtimeConnection.Kiosk kiosk && kiosk.credentialId().equals(credentialId), RealtimeCloseStatus.UNAUTHENTICATED);
    }

    private void endAll(Predicate<RealtimeConnection.Identity> ended, CloseStatus status) {
        endings.incrementAndGet();
        for (var connection : connections.values()) {
            var who = connection.identity;
            if (who != null && ended.test(who)) end(connection, status);
        }
    }

    void end(RealtimeConnection connection, CloseStatus status) {
        if (!connections.remove(connection.id(), connection)) return;
        connection.markReady();
        workers.run(() -> connection.close(status));
    }

    // ---- sending (virtual threads) ----

    public void send(RealtimeConnection connection, List<String> messages) {
        try {
            connection.awaitReady();
            for (String message : messages) {
                if (!connections.containsKey(connection.id())) return;
                connection.send(new TextMessage(message));
                stats.sent.increment();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException ex) {
            // Gone, or too slow (5 s / 64 KB): only this connection ends.
            end(connection, CloseStatus.SESSION_NOT_RELIABLE);
        }
    }

    private void ping(RealtimeConnection connection) {
        try {
            connection.awaitReady();
            connection.send(new PingMessage());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException ex) {
            end(connection, CloseStatus.SESSION_NOT_RELIABLE);
        }
    }

    // ---- timers ----

    private void tick() {
        long now = System.nanoTime();
        var time = clock.instant();
        long heartbeat = properties.heartbeat().toNanos();
        for (var connection : connections.values()) {
            var who = connection.identity;
            if (who == null) {
                if (now - connection.openedNanos >= properties.authTimeout().toNanos()) {
                    stats.failedAuth.increment();
                    end(connection, RealtimeCloseStatus.UNAUTHENTICATED);
                }
            } else if (who.expiredAt(time)) {
                end(connection, RealtimeCloseStatus.UNAUTHENTICATED);
            } else if (connection.blockedMillis() > properties.sendTimeout().toMillis()) {
                end(connection, CloseStatus.SESSION_NOT_RELIABLE);
            } else if (now - connection.lastPongNanos >= 2 * heartbeat) {
                end(connection, CloseStatus.GOING_AWAY);
            } else if (now - connection.lastPingNanos >= heartbeat) {
                connection.lastPingNanos = now;
                workers.run(() -> ping(connection));
            }
        }
    }

    private void logStats() {
        log.info("Realtime: {} open connection(s); last 5 minutes: {} sent, {} coalesced, {} reduced to reload, {} failed authentication(s)", connections.size(),
                stats.sent.sumThenReset(), stats.coalesced.sumThenReset(), stats.reduced.sumThenReset(), stats.failedAuth.sumThenReset());
    }

    // ---- lifecycle: the default phase stops this before the web server, so clients hear 1012 and reconnect with a back-off ----

    @Override
    public void start() {
        running = true;
        workers.every(TICK, this::tick);
        workers.every(LOG_EVERY, this::logStats);
    }

    @Override
    public void stop() {
        synchronized (this) {
            running = false;
        }
        for (var connection : connections.values()) end(connection, CloseStatus.SERVICE_RESTARTED);
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
