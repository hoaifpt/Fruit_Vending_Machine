package com.fruitmachine.backend.security.user;

import com.fruitmachine.backend.user.enums.UserStatus;
import java.util.Collection;
import java.util.UUID;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.User;

public final class AuthenticatedUser extends User {
    private final UUID id;
    /** Issue #141: when the password was last changed (whole seconds); null when never. */
    private final java.time.Instant passwordChangedAt;
    /** Issue #160. */
    private final boolean mustChangePassword;

    public AuthenticatedUser(UUID id, String email, String passwordHash, UserStatus status,
            Collection<? extends GrantedAuthority> authorities) {
        this(id, email, passwordHash, status, authorities, null);
    }

    public AuthenticatedUser(UUID id, String email, String passwordHash, UserStatus status,
            Collection<? extends GrantedAuthority> authorities, java.time.Instant passwordChangedAt) {
        this(id, email, passwordHash, status, authorities, passwordChangedAt, false);
    }

    public AuthenticatedUser(UUID id, String email, String passwordHash, UserStatus status,
            Collection<? extends GrantedAuthority> authorities, java.time.Instant passwordChangedAt, boolean mustChangePassword) {
        super(email, passwordHash, status == UserStatus.ACTIVE, true, true,
                status != UserStatus.LOCKED, authorities);
        this.id = id;
        this.passwordChangedAt = passwordChangedAt;
        this.mustChangePassword = mustChangePassword;
    }

    public boolean isMustChangePassword() {
        return mustChangePassword;
    }

    public UUID getId() {
        return id;
    }

    public java.time.Instant getPasswordChangedAt() {
        return passwordChangedAt;
    }
}
