package com.fruitmachine.backend.realtime.websocket;

import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import java.util.Map;
import java.util.EnumMap;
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
    private final Map<RealtimeTopic, TopicOnly> topicOnly = new EnumMap<>(RealtimeTopic.class);
    /** Opened once READY was handed to the socket: a change of that very moment waits for it, so it is neither lost nor sent first. */
    private final CountDownLatch ready = new CountDownLatch(1);

    RealtimeConnection(ConcurrentWebSocketSessionDecorator session, String clientIp) {
        this.session = session;
        this.clientIp = clientIp;
    }

    String id() {
        return session.getId();
    }

    public RealtimeTopic.Detail detailOf(RealtimeTopic topic, Set<UUID> onlyUsers) {
        Identity who = identity;
        if (who == null) return RealtimeTopic.Detail.NOTHING;
        if (onlyUsers == null) return topic.detailFor(who.authorities());
        return onlyUsers.contains(who.userId()) ? RealtimeTopic.Detail.FULL : RealtimeTopic.Detail.NOTHING;
    }

    /** The messages without details of one topic to this connection. Used by the timer thread only. */
    public static final class TopicOnly {
        public long lastSentNanos;
        public boolean sentBefore;
        /** The latest change not told yet; null = none is waiting. */
        public Instant waiting;
    }

    public TopicOnly topicOnly(RealtimeTopic topic) {
        return topicOnly.computeIfAbsent(topic, t -> new TopicOnly());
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
