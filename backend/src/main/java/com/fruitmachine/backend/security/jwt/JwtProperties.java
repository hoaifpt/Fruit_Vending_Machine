package com.fruitmachine.backend.security.jwt;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("security.jwt")
public record JwtProperties(String secret, long expirationSeconds, Long refreshExpirationSeconds) {
    /** Issue #141: refresh tokens last 7 days unless configured. */
    public static final long DEFAULT_REFRESH_SECONDS = 604800;

    /** The binding constructor (the record has a second one for tests and callers that keep the default refresh lifetime). */
    @org.springframework.boot.context.properties.bind.ConstructorBinding
    public JwtProperties {
    }

    public JwtProperties(String secret, long expirationSeconds) {
        this(secret, expirationSeconds, null);
    }

    public long refreshSeconds() {
        return refreshExpirationSeconds == null ? DEFAULT_REFRESH_SECONDS : refreshExpirationSeconds;
    }

    // Do not let record-generated toString expose configuration secrets.
    @Override
    public String toString() {
        return "JwtProperties[secret=REDACTED, expirationSeconds=" + expirationSeconds + ", refreshExpirationSeconds=" + refreshSeconds() + "]";
    }
}
