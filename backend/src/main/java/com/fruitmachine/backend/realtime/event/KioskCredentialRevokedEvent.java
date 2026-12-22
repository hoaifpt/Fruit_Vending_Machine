package com.fruitmachine.backend.realtime.event;

import java.util.UUID;

/** A kiosk key was revoked, unpaired or replaced: its realtime connections are closed after the commit. */
public record KioskCredentialRevokedEvent(UUID credentialId) {
}
