package com.fruitmachine.backend.machine.kiosk.repository;

import com.fruitmachine.backend.machine.kiosk.entity.KioskPairingCode;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface KioskPairingCodeRepository extends JpaRepository<KioskPairingCode, UUID> {
    /** The code being redeemed, locked: a concurrent second use waits and then sees it used. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from KioskPairingCode c where c.codeHash = :hash")
    Optional<KioskPairingCode> findForUpdateByCodeHash(@Param("hash") String codeHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from KioskPairingCode c where c.machineId = :machineId and c.usedAt is null and c.cancelledAt is null")
    Optional<KioskPairingCode> findOpenForUpdateByMachineId(@Param("machineId") UUID machineId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from KioskPairingCode c where c.id = :id and c.machineId = :machineId")
    Optional<KioskPairingCode> findForUpdateByIdAndMachineId(@Param("id") UUID id, @Param("machineId") UUID machineId);

    @EntityGraph(attributePaths = {"createdBy", "cancelledBy"})
    @Query("select c from KioskPairingCode c where c.machineId = :machineId order by c.createdAt desc, c.id")
    List<KioskPairingCode> findHistoryByMachineId(@Param("machineId") UUID machineId);
}
