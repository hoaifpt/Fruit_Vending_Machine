package com.fruitmachine.backend.realtime.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fruitmachine.backend.realtime.config.RealtimeProperties;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.realtime.websocket.RealtimeConnection;
import com.fruitmachine.backend.realtime.websocket.RealtimeSessions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;

/**
 * Changes wait {@code coalesceWindow} from their first occurrence, so repeats of the same change become one message. The queue is bounded: when
 * it is full, everything waiting for the topic of the new change is replaced by one message without id ("reload this topic").
 */
@RequiredArgsConstructor
public class RealtimeBroadcaster {
    private record Key(RealtimeTopic topic, UUID id, Set<UUID> onlyUsers) { }

    private static final class Pending {
        final UUID machineId;
        final long dueNanos;
        Instant at;

        Pending(UUID machineId, long dueNanos, Instant at) {
            this.machineId = machineId;
            this.dueNanos = dueNanos;
            this.at = at;
        }
    }

    private final RealtimeProperties properties;
    private final RealtimeSessions sessions;
    private final RealtimeWorkers workers;
    private final RealtimeStats stats;
    private final ObjectMapper json;
    private final Clock clock;
    /** Insertion order is due order. Guarded by this. */
    private final Map<Key, Pending> pending = new LinkedHashMap<>();
    /** Topics reduced to one "reload" message that is still waiting. Guarded by this. */
    private final Map<RealtimeTopic, Key> reduced = new java.util.EnumMap<>(RealtimeTopic.class);
    private boolean flushPlanned;

    /** Constant work: called on the thread that just committed. */
    public synchronized void enqueue(DataChangedEvent event) {
        Instant at = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        if (reduced.containsKey(event.topic())) {
            reduce(event, at);
            return;
        }
        var key = new Key(event.topic(), event.id(), event.onlyUsers());
        Pending waiting = pending.get(key);
        if (waiting != null) {
            waiting.at = at;
            stats.coalesced.increment();
            return;
        }
        if (pending.size() >= properties.queueCapacity()) {
            reduce(event, at);
        } else {
            pending.put(key, new Pending(event.machineId(), due(), at));
        }
        planFlush(properties.coalesceWindow());
    }

    /** One message without id for the topic, to everybody who was going to receive one of the replaced messages. */
    private void reduce(DataChangedEvent event, Instant at) {
        stats.reduced.increment();
        Key before = reduced.get(event.topic());
        if (before != null) {
            if (event.onlyUsers() == null || before.onlyUsers() == null || before.onlyUsers().containsAll(event.onlyUsers())) {
                pending.get(before).at = at;
                return;
            }
            // Named receivers: add them, keeping the due time.
            Pending waiting = pending.remove(before);
            var users = new HashSet<>(before.onlyUsers());
            users.addAll(event.onlyUsers());
            put(event.topic(), users, new Pending(null, waiting.dueNanos, at));
            return;
        }
        Set<UUID> users = event.onlyUsers() == null ? null : new HashSet<>(event.onlyUsers());
        var entries = pending.keySet().iterator();
        while (entries.hasNext()) {
            Key key = entries.next();
            if (key.topic() != event.topic()) continue;
            if (key.onlyUsers() == null) users = null;
            else if (users != null) users.addAll(key.onlyUsers());
            entries.remove();
            stats.reduced.increment();
        }
        put(event.topic(), users, new Pending(null, due(), at));
    }

    private void put(RealtimeTopic topic, Set<UUID> users, Pending value) {
        var key = new Key(topic, null, users == null ? null : Set.copyOf(users));
        pending.put(key, value);
        reduced.put(topic, key);
    }

    private long due() {
        return System.nanoTime() + properties.coalesceWindow().toNanos();
    }

    private void planFlush(Duration delay) {
        if (flushPlanned) return;
        flushPlanned = true;
        workers.later(delay, this::flush);
    }

    private void flush() {
        send(takeDue());
    }

    private synchronized Map<Key, Pending> takeDue() {
        flushPlanned = false;
        long now = System.nanoTime();
        var due = new LinkedHashMap<Key, Pending>();
        long next = Long.MAX_VALUE;
        var entries = pending.entrySet().iterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            long wait = entry.getValue().dueNanos - now;
            if (wait > 0) {
                next = Math.min(next, wait);
                // A reduced topic whose receivers grew sits behind later entries; everything else is in due order.
                if (reduced.isEmpty()) break;
                continue;
            }
            due.put(entry.getKey(), entry.getValue());
            reduced.remove(entry.getKey().topic(), entry.getKey());
            entries.remove();
        }
        if (next != Long.MAX_VALUE) planFlush(Duration.ofNanos(next));
        return due;
    }

    /** One task per connection, so a slow client delays neither this thread nor another client. */
    private void send(Map<Key, Pending> changes) {
        if (changes.isEmpty()) return;
        var connections = sessions.authenticated();
        if (connections.isEmpty()) return;
        Map<RealtimeConnection, List<String>> outgoing = new LinkedHashMap<>();
        changes.forEach((key, change) -> {
            String message = null;
            for (RealtimeConnection connection : connections) {
                if (!connection.receives(key.topic(), key.onlyUsers())) continue;
                if (message == null) message = message(key, change);
                outgoing.computeIfAbsent(connection, c -> new ArrayList<>()).add(message);
            }
        });
        outgoing.forEach((connection, messages) -> workers.run(() -> sessions.send(connection, messages)));
    }

    /** Only these fields: never a status, an amount, a name or any other business data. */
    private String message(Key key, Pending change) {
        var body = json.createObjectNode().put("type", "CHANGED").put("eventId", UUID.randomUUID().toString()).put("topic", key.topic().name());
        if (key.id() != null) body.put("id", key.id().toString());
        if (change.machineId != null) body.put("machineId", change.machineId.toString());
        body.put("at", change.at.toString());
        try {
            return json.writeValueAsString(body);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Realtime message not written");
        }
    }
}
