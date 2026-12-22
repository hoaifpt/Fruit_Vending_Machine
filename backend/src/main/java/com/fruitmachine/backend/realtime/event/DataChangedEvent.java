package com.fruitmachine.backend.realtime.event;

import java.util.Set;
import java.util.UUID;

/**
 * Data of a topic changed. Published by the service that changes it, INSIDE the transaction of the change; open screens are told after the
 * commit, and nothing is sent on a rollback.
 *
 * @param id what changed; null = reload everything of this topic
 * @param machineId only when the change belongs to one machine
 * @param onlyUsers the only receivers; null = everybody who may read the topic
 */
public record DataChangedEvent(RealtimeTopic topic, UUID id, UUID machineId, Set<UUID> onlyUsers) {
    public DataChangedEvent {
        onlyUsers = onlyUsers == null ? null : Set.copyOf(onlyUsers);
    }

    public static DataChangedEvent of(RealtimeTopic topic, UUID id, UUID machineId) {
        return new DataChangedEvent(topic, id, machineId, null);
    }

    /** Told to one user who has a stake in the change, whatever their permissions. */
    public static DataChangedEvent to(UUID user, RealtimeTopic topic, UUID id, UUID machineId) {
        return new DataChangedEvent(topic, id, machineId, Set.of(user));
    }

    public static DataChangedEvent notification(UUID id, Set<UUID> users) {
        return new DataChangedEvent(RealtimeTopic.NOTIFICATION, id, null, users);
    }
}
