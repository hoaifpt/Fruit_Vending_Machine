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
    sealed interface Identity {
        boolean expiredAt(Instant now);

        /** The same user, or the same kiosk key. */
        boolean sameHolder(Identity other);

        RealtimeTopic.Detail detailOf(RealtimeTopic topic, UUID id, UUID machineId, Set<UUID> onlyUsers);
    }

    /** @param sessionId the login session of the token; null for a token issued before issue #200 */
    record User(UUID userId, UUID sessionId, Set<String> authorities, Instant expiresAt) implements Identity {
        @Override
        public boolean expiredAt(Instant now) {
            return !expiresAt.isAfter(now);
        }

        @Override
        public boolean sameHolder(Identity other) {
            return other instanceof User user && user.userId.equals(userId);
        }

        @Override
        public RealtimeTopic.Detail detailOf(RealtimeTopic topic, UUID id, UUID machineId, Set<UUID> onlyUsers) {
            if (onlyUsers == null) return topic.detailFor(authorities);
            return onlyUsers.contains(userId) ? RealtimeTopic.Detail.FULL : RealtimeTopic.Detail.NOTHING;
        }
    }

    /** A kiosk key has no expiry: the connection ends when the key is revoked. */
    record Kiosk(UUID credentialId, UUID machineId) implements Identity {
        @Override
        public boolean expiredAt(Instant now) {
            return false;
        }

        @Override
        public boolean sameHolder(Identity other) {
            return other instanceof Kiosk kiosk && kiosk.credentialId.equals(credentialId);
        }

        /** Its own machine, or "reload" for everybody; a change that names something but no machine is not told. */
        @Override
        public RealtimeTopic.Detail detailOf(RealtimeTopic topic, UUID id, UUID changedMachine, Set<UUID> onlyUsers) {
            boolean concerned = changedMachine == null ? id == null : changedMachine.equals(machineId);
            return topic.forKiosks() && onlyUsers == null && concerned ? RealtimeTopic.Detail.FULL : RealtimeTopic.Detail.NOTHING;
        }
    }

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

    public RealtimeTopic.Detail detailOf(RealtimeTopic topic, UUID id, UUID machineId, Set<UUID> onlyUsers) {
        Identity who = identity;
        return who == null ? RealtimeTopic.Detail.NOTHING : who.detailOf(topic, id, machineId, onlyUsers);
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
