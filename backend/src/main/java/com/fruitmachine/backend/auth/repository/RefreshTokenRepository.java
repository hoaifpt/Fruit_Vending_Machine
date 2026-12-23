package com.fruitmachine.backend.auth.repository;

import com.fruitmachine.backend.auth.entity.RefreshToken;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {
    /** The token row, locked: two refreshes with one token are serialised (the second one is a reuse). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from RefreshToken t where t.tokenHash = :hash")
    Optional<RefreshToken> findForUpdateByTokenHash(@Param("hash") String tokenHash);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update RefreshToken t set t.revokedAt = :at, t.revokeReason = :reason where t.familyId = :family and t.revokedAt is null")
    int revokeFamily(@Param("family") UUID familyId, @Param("reason") String reason, @Param("at") Instant at);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update RefreshToken t set t.revokedAt = :at, t.revokeReason = :reason where t.userId = :user and t.revokedAt is null")
    int revokeUser(@Param("user") UUID userId, @Param("reason") String reason, @Param("at") Instant at);

    /** Issue #155: the successor of a token sent twice, locked with it. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from RefreshToken t where t.id = :id")
    Optional<RefreshToken> findForUpdateById(@Param("id") UUID id);

    /**
     * Issue #155: the sessions (families) of a user that are not ended yet. Issue #200: a token that a refresh inserted while its session was being
     * ended is not revoked itself; its session is ended all the same.
     */
    @Query("select distinct t.familyId from RefreshToken t where t.userId = :user and t.revokedAt is null and not exists (select 1 from RefreshToken r"
            + " where r.familyId = t.familyId and r.revokedAt is not null and r.revokeReason <> 'SUPERSEDED')")
    java.util.List<UUID> openFamilies(@Param("user") UUID userId);

    /** Issue #155, #200: why a session was ended; empty = it goes on (a SUPERSEDED token does not end it). Read on every authenticated request. */
    @Query("select distinct t.revokeReason from RefreshToken t where t.familyId = :family and t.revokedAt is not null and t.revokeReason <> 'SUPERSEDED'")
    java.util.Set<String> endReasons(@Param("family") UUID familyId);

    /** Issue #200: the open tokens of sessions about to be ended, oldest first: the order in which a refresh locks a token and its successor. */
    @Query(value = "SELECT id FROM refresh_tokens WHERE family_id IN (:families) AND revoked_at IS NULL ORDER BY created_at, id FOR UPDATE", nativeQuery = true)
    java.util.List<UUID> lockOpenOf(@Param("families") java.util.Collection<UUID> familyIds);

    @Modifying
    @Query("delete from RefreshToken t where t.expiresAt < :cutoff")
    int deleteExpiredBefore(@Param("cutoff") Instant cutoff);
}
