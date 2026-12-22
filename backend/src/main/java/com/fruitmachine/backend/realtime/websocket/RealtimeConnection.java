package com.fruitmachine.backend.realtime.websocket;

import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import java.io.IOException;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

/** One open socket. Times of the socket itself are monotonic; the token expiry follows the application clock. */
public final class RealtimeConnection {
    /** Who the connection belongs to, as of the last AUTH; replaced as a whole. */
    record Identity(UUID userId, Set<String> authorities, Instant expiresAt) { }

    private final ConcurrentWebSocketSessionDecorator session;
    final String clientIp;
    final long openedNanos = System.nanoTime();
    volatile long lastPingNanos = openedNanos;
    volatile long lastPongNanos = openedNanos;
    volatile Identity identity;
    /** Opened once READY was handed to the socket: a change of that very moment waits for it, so it is neither lost nor sent first. */
    private final CountDownLatch ready = new CountDownLatch(1);

    RealtimeConnection(ConcurrentWebSocketSessionDecorator session, String clientIp) {
        this.session = session;
        this.clientIp = clientIp;
    }

    String id() {
        return session.getId();
    }

    public boolean receives(RealtimeTopic topic, Set<UUID> onlyUsers) {
        Identity who = identity;
        return who != null && (onlyUsers == null ? topic.readableWith(who.authorities()) : onlyUsers.contains(who.userId()));
    }

    void markReady() {
        ready.countDown();
    }

    void awaitReady() throws InterruptedException {
        ready.await();
    }

    void send(WebSocketMessage<?> message) throws IOException {
        session.sendMessage(message);
    }

    /** How long the send in progress has been blocked by a client that does not read; 0 = none. */
    long blockedMillis() {
        return session.getTimeSinceSendStarted();
    }

    void close(CloseStatus status) {
        try {
            session.close(status);
        } catch (IOException | RuntimeException ex) {
            // The socket is already gone.
        }
    }
}
