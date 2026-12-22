package com.fruitmachine.backend.user.entity;

import com.fruitmachine.backend.common.entity.UpdatedEntity;
import com.fruitmachine.backend.user.enums.UserStatus;

import jakarta.persistence.*;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor
public class User extends UpdatedEntity {
    @Column(name = "email", length = 254, nullable = false, unique = true)
    private String email;

    @Column(name = "password_hash", length = 255, nullable = false)
    private String passwordHash;

    @Column(name = "full_name", length = 200, nullable = false)
    private String fullName;

    @Column(name = "phone", length = 32)
    private String phone;

    /** Issue #141: access tokens issued before this instant (whole seconds) are refused. */
    @Column(name = "password_changed_at", columnDefinition = "timestamptz")
    private java.time.Instant passwordChangedAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", length = 16, nullable = false)
    private UserStatus status = UserStatus.ACTIVE;

    /** Issue #160: a temporary password set by an Administrator; only change-password (and me, logout, refresh) until it is changed. */
    @Column(name = "must_change_password", nullable = false)
    private boolean mustChangePassword;

    @OneToMany(mappedBy = "user", fetch = FetchType.LAZY)
    @Setter(AccessLevel.NONE)
    private Set<UserRole> roleMemberships = new HashSet<>();

    /** Read-only derived roles; use the repository fetch graph outside a persistence context. */
    @Transient
    public Set<Role> getRoles() {
        return roleMemberships.stream().map(UserRole::getRole).collect(Collectors.toUnmodifiableSet());
    }
}
