package com.fruitmachine.backend.auth.repository;

import com.fruitmachine.backend.auth.entity.PasswordResetToken;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PasswordResetTokenRepository extends JpaRepository<PasswordResetToken, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from PasswordResetToken t where t.tokenHash = :hash")
    Optional<PasswordResetToken> findForUpdateByTokenHash(@Param("hash") String tokenHash);

    Optional<PasswordResetToken> findByTokenHash(String tokenHash);

    /** The user's open links (neither used nor invalidated) end now. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update PasswordResetToken t set t.invalidatedAt = :at where t.userId = :user and t.usedAt is null and t.invalidatedAt is null")
    int invalidateOpen(@Param("user") UUID userId, @Param("at") Instant at);

    @Modifying
    @Query("delete from PasswordResetToken t where t.createdAt < :cutoff")
    int deleteCreatedBefore(@Param("cutoff") Instant cutoff);
}
