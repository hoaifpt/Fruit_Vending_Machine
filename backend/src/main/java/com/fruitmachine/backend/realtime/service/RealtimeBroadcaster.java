package com.fruitmachine.backend.realtime.service;

import java.util.EnumMap;
import java.util.HashMap;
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
 * it is full, everything waiting for the topic of the new change is replaced by messages without id ("reload this topic"): one to those who may
 * read the topic and one to the users named by the replaced changes. Whoever is told without details gets at most one message per
 * {@code topicOnlyInterval}; the last change is told at the end of that time.
 */
@RequiredArgsConstructor
public class RealtimeBroadcaster {
    private record Key(RealtimeTopic topic, UUID id, Set<UUID> onlyUsers) { }

    /** Those who may read the topic, or the users its events name: two audiences that are never merged. */
    private record Audience(RealtimeTopic topic, boolean named) {
        static Audience of(Key key) {
            return new Audience(key.topic(), key.onlyUsers() != null);
        }
    }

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
    /** "Reload" messages that are still waiting. Guarded by this. */
    private final Map<Audience, Key> reduced = new HashMap<>();
    private boolean flushPlanned;

    /** Constant work: called on the thread that just committed. */
    public synchronized void enqueue(DataChangedEvent event) {
        Instant at = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        var key = new Key(event.topic(), event.id(), event.onlyUsers());
        if (reduced.containsKey(new Audience(event.topic(), false)) || reduced.containsKey(new Audience(event.topic(), true))) {
            reload(key, due(), at);
            return;
        }
        Pending waiting = pending.get(key);
        if (waiting != null) {
            waiting.at = at;
            stats.coalesced.increment();
            return;
        }
        if (pending.size() >= properties.queueCapacity()) {
            reduce(key, at);
        } else {
            pending.put(key, new Pending(event.machineId(), due(), at));
        }
        planFlush(properties.coalesceWindow());
    }

    /** Everything waiting for the topic becomes one message without id per audience, to everybody who was going to receive one of them. */
    private void reduce(Key change, Instant at) {
        var replaced = pending.keySet().stream().filter(key -> key.topic() == change.topic()).toList();
        replaced.forEach(pending::remove);
        long due = due();
        replaced.forEach(key -> reload(key, due, at));
        reload(change, due, at);
    }

    /** Adds the receivers of a change to the waiting "reload" message of its audience, or starts one. */
    private void reload(Key change, long due, Instant at) {
        stats.reduced.increment();
        var audience = Audience.of(change);
        Key before = reduced.get(audience);
        if (before != null && (!audience.named() || before.onlyUsers().containsAll(change.onlyUsers()))) {
            pending.get(before).at = at;
            return;
        }
        Set<UUID> users = change.onlyUsers();
        if (before != null) {
            // More receivers, same due time.
            due = pending.remove(before).dueNanos;
            var all = new HashSet<>(before.onlyUsers());
            all.addAll(users);
            users = Set.copyOf(all);
        }
        var key = new Key(change.topic(), null, users);
        pending.put(key, new Pending(null, due, at));
        reduced.put(audience, key);
        planFlush(properties.coalesceWindow());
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
            reduced.remove(Audience.of(entry.getKey()), entry.getKey());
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
        Map<RealtimeConnection, Map<RealtimeTopic, Instant>> withoutDetails = new LinkedHashMap<>();
        changes.forEach((key, change) -> {
            String message = null;
            for (RealtimeConnection connection : connections) {
                var detail = connection.detailOf(key.topic(), key.id(), change.machineId, key.onlyUsers());
                if (detail == RealtimeTopic.Detail.TOPIC_ONLY) {
                    withoutDetails.computeIfAbsent(connection, c -> new EnumMap<>(RealtimeTopic.class))
                            .merge(key.topic(), change.at, (one, other) -> one.isAfter(other) ? one : other);
                }
                if (detail != RealtimeTopic.Detail.FULL) continue;
                if (message == null) message = message(key.topic(), key.id(), change.machineId, change.at);
                outgoing.computeIfAbsent(connection, c -> new ArrayList<>()).add(message);
            }
        });
        outgoing.forEach((connection, messages) -> workers.run(() -> sessions.send(connection, messages)));
        withoutDetails.forEach((connection, topics) -> topics.forEach((topic, at) -> tellWithoutDetails(connection, topic, at)));
    }

    /** Now, or together with later changes once the interval since the last such message is over. Timer thread only. */
    private void tellWithoutDetails(RealtimeConnection connection, RealtimeTopic topic, Instant at) {
        var state = connection.topicOnly(topic);
        if (state.waiting != null) {
            state.waiting = at;
            return;
        }
        long wait = state.sentBefore ? state.lastSentNanos + properties.topicOnlyInterval().toNanos() - System.nanoTime() : 0;
        if (wait > 0) {
            state.waiting = at;
            workers.later(Duration.ofNanos(wait), () -> {
                Instant last = state.waiting;
                state.waiting = null;
                // The connection may have ended, or authenticated again with other permissions.
                if (connection.detailOf(topic, null, null, null) != RealtimeTopic.Detail.NOTHING && sessions.authenticated().contains(connection))
                    sendWithoutDetails(connection, topic, state, last);
            });
            return;
        }
        sendWithoutDetails(connection, topic, state, at);
    }

    private void sendWithoutDetails(RealtimeConnection connection, RealtimeTopic topic, RealtimeConnection.TopicOnly state, Instant at) {
        state.lastSentNanos = System.nanoTime();
        state.sentBefore = true;
        String message = message(topic, null, null, at);
        workers.run(() -> sessions.send(connection, List.of(message)));
    }

    /** Only these fields: never a status, an amount, a name or any other business data. */
    private String message(RealtimeTopic topic, UUID id, UUID machineId, Instant at) {
        var body = json.createObjectNode().put("type", "CHANGED").put("eventId", UUID.randomUUID().toString()).put("topic", topic.name());
        if (id != null) body.put("id", id.toString());
        if (machineId != null) body.put("machineId", machineId.toString());
        body.put("at", at.toString());
        try {
            return json.writeValueAsString(body);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Realtime message not written");
        }
    }
}
