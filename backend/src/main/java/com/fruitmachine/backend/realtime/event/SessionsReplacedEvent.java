package com.fruitmachine.backend.realtime.event;

import java.util.Set;
import java.util.UUID;

/** Issue #200: a new login ended these sessions (token families): only their realtime connections are closed after the commit. */
public record SessionsReplacedEvent(UUID userId, Set<UUID> sessionIds) {
}
