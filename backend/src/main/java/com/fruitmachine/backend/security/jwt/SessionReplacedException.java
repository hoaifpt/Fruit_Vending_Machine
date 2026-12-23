package com.fruitmachine.backend.security.jwt;

import org.springframework.security.core.AuthenticationException;

/** Issue #200: the session of the access token was ended by a newer login of the same ADMIN account. */
public class SessionReplacedException extends AuthenticationException {
    public SessionReplacedException() {
        super("The account signed in elsewhere");
    }
}
