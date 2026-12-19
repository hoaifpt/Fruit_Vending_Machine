package com.fruitmachine.backend.machine.repository;

import java.util.List;
import org.springframework.data.domain.Limit;
import com.fruitmachine.backend.machine.entity.Machine;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MachineRepository extends JpaRepository<Machine, UUID>, JpaSpecificationExecutor<Machine> {
    boolean existsByCode(String code);

    /** Machine messages name the machine by code (topic and envelope); presence is written by MachinePresenceService. */
    @Query("select m.id from Machine m where m.code = :code")
    Optional<UUID> findIdByCode(@Param("code") String code);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Machine m where m.id = :id")
    Optional<Machine> findForUpdateById(@Param("id") UUID id);

    /** Issue #166: an edit through the API; the caller holds the row lock. System writes never call it. */
    @org.springframework.data.jpa.repository.Modifying
    @Query(value = "UPDATE machines SET edit_version = edit_version + 1 WHERE id = :id", nativeQuery = true)
    int bumpEditVersion(@Param("id") UUID id);

    /** Shared lock: serializes with status/configuration writes (PESSIMISTIC_WRITE) without blocking other orders. */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select m from Machine m where m.id = :id")
    Optional<Machine> findForShareById(@Param("id") UUID id);

    /** Issue #107: choices by code or name; INACTIVE machines only on request. */
    @Query("""
            select new com.fruitmachine.backend.machine.dto.MachineOptionResponse(m.id, m.code, m.name, m.status) from Machine m
            where (:includeInactive = true or m.status <> com.fruitmachine.backend.machine.enums.MachineStatus.INACTIVE)
              and (locate(:needle, lower(m.code)) > 0 or locate(:needle, lower(m.name)) > 0) order by m.name, m.code""")
    List<com.fruitmachine.backend.machine.dto.MachineOptionResponse> findOptions(@Param("needle") String needle,
            @Param("includeInactive") boolean includeInactive, Limit limit);
}
