package com.fruitmachine.backend.realtime.websocket;

import org.springframework.web.socket.CloseStatus;

/** Close codes of the contract (api-contract/realtime.md). */
public final class RealtimeCloseStatus {
    /** Not authenticated, invalid or expired token, or the session was ended (locked account, changed password). */
    public static final CloseStatus UNAUTHENTICATED = new CloseStatus(4401, "UNAUTHENTICATED");
    /** Issue #200: a newer login of the same ADMIN account ended the session. Same code, its own reason. */
    public static final CloseStatus SESSION_REPLACED = new CloseStatus(4401, "SESSION_REPLACED");
    public static final CloseStatus PASSWORD_CHANGE_REQUIRED = new CloseStatus(4403, "PASSWORD_CHANGE_REQUIRED");
    public static final CloseStatus TOO_MANY_CONNECTIONS = new CloseStatus(4429, "TOO_MANY_CONNECTIONS");

    private RealtimeCloseStatus() {
    }
}
