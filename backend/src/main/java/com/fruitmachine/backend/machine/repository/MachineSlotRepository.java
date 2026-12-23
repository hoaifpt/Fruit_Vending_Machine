package com.fruitmachine.backend.machine.repository;

import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.machine.enums.SlotStatus;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface MachineSlotRepository extends JpaRepository<MachineSlot, UUID> {
    /** Issue #195: the caller holds the machine row lock, so no column is added meanwhile. */
    @Query("select s.slotCode from MachineSlot s where s.machineId = :machineId")
    List<String> findCodesByMachineId(@Param("machineId") UUID machineId);
    Page<MachineSlot> findByMachineId(UUID machineId, Pageable pageable);
    Page<MachineSlot> findByMachineIdAndStatus(UUID machineId, SlotStatus status, Pageable pageable);
    Optional<MachineSlot> findByIdAndMachineId(UUID id, UUID machineId);
    @Query("select s.machineId from MachineSlot s where s.id = :id")
    Optional<UUID> findMachineIdById(@Param("id") UUID id);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from MachineSlot s where s.id = :id")
    Optional<MachineSlot> findForUpdateById(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from MachineSlot s where s.id = :id and s.machineId = :machineId")
    Optional<MachineSlot> findForUpdateByIdAndMachineId(@Param("id") UUID id, @Param("machineId") UUID machineId);

    /** Issue #166: an edit through the API; the caller holds the row lock. System writes never call it. */
    @org.springframework.data.jpa.repository.Modifying
    @Query(value = "UPDATE machine_slots SET edit_version = edit_version + 1 WHERE id = :id", nativeQuery = true)
    int bumpEditVersion(@Param("id") UUID id);

    /** Locks slots in id order so concurrent orders on overlapping slots never deadlock. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from MachineSlot s where s.id in :ids and s.machineId = :machineId order by s.id")
    List<MachineSlot> findAllForUpdateByIdInAndMachineId(@Param("ids") Collection<UUID> ids, @Param("machineId") UUID machineId);

    /** Issue #118: slots of the machine with a gate open, in slot-code order. While there is one, nothing is sold and nobody checks out. */
    @Query("select s from MachineSlot s where s.machineId = :machineId and (s.lowerOpen = true or s.upperOpen = true) order by s.slotCode")
    List<MachineSlot> findWithOpenGates(@Param("machineId") UUID machineId);

    /** Issue #118: codes of the slots that hold bowls but none in the selling position. */
    @Query("""
            select s.slotCode from MachineSlot s where s.machineId = :machineId and s.headReady = false and exists (
                select 1 from InventoryItem i where i.slotId = s.id and i.status in (com.fruitmachine.backend.inventory.enums.InventoryStatus.AVAILABLE,
                    com.fruitmachine.backend.inventory.enums.InventoryStatus.RESERVED, com.fruitmachine.backend.inventory.enums.InventoryStatus.EXPIRED,
                    com.fruitmachine.backend.inventory.enums.InventoryStatus.DISPENSE_FAILED)) order by s.slotCode""")
    List<String> findHeadNotReadyCodes(@Param("machineId") UUID machineId);

    /** Issue #91: slots of the machine locked in id order (BOOT reconciliation). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from MachineSlot s where s.machineId = :machineId order by s.id")
    List<MachineSlot> findAllForUpdateByMachineId(@Param("machineId") UUID machineId);

    /** Issues #91, #118: slots of the machine with a gate open since before {@code openedBefore} whose reminder was not sent yet. */
    @Query("select s.id from MachineSlot s where s.machineId = :machineId and s.gatesOpenRemindedAt is null and s.gatesOpenedAt < :openedBefore order by s.slotCode")
    List<UUID> findGateReminderDue(@Param("machineId") UUID machineId, @Param("openedBefore") java.time.Instant openedBefore);
}
