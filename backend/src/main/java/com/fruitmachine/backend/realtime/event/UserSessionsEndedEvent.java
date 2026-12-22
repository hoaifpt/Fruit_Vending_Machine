package com.fruitmachine.backend.realtime.event;

import java.util.UUID;

/** The user was locked or disabled, or the password was changed or reset: their realtime connections are closed after the commit. */
public record UserSessionsEndedEvent(UUID userId) {
}
