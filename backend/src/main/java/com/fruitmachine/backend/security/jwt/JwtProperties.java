package com.fruitmachine.backend.security.jwt;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("security.jwt")
public record JwtProperties(String secret, long expirationSeconds, Long refreshExpirationSeconds, Long refreshReuseGraceSeconds) {
    /** Issue #141: refresh tokens last 7 days unless configured. */
    public static final long DEFAULT_REFRESH_SECONDS = 604800;

    /** The binding constructor (the record has a second one for tests and callers that keep the default refresh lifetime). */
    @org.springframework.boot.context.properties.bind.ConstructorBinding
    public JwtProperties {
    }

    /** Issue #155: a used refresh token sent again within this many seconds gets a new pair (lost answer); 0 turns it off. */
    public static final long DEFAULT_REUSE_GRACE_SECONDS = 60;

    public JwtProperties(String secret, long expirationSeconds) {
        this(secret, expirationSeconds, null, null);
    }

    public long reuseGraceSeconds() {
        return refreshReuseGraceSeconds == null ? DEFAULT_REUSE_GRACE_SECONDS : refreshReuseGraceSeconds;
    }

    public long refreshSeconds() {
        return refreshExpirationSeconds == null ? DEFAULT_REFRESH_SECONDS : refreshExpirationSeconds;
    }

    // Do not let record-generated toString expose configuration secrets.
    @Override
    public String toString() {
        return "JwtProperties[secret=REDACTED, expirationSeconds=" + expirationSeconds + ", refreshExpirationSeconds=" + refreshSeconds()
                + ", refreshReuseGraceSeconds=" + reuseGraceSeconds() + "]";
    }
}
