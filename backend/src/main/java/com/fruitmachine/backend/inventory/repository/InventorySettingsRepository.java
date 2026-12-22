package com.fruitmachine.backend.inventory.repository;

import com.fruitmachine.backend.inventory.entity.InventorySettings;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** The singleton setting; no save of new rows and no delete. */
public interface InventorySettingsRepository extends Repository<InventorySettings, UUID> {
    @Query("select s from InventorySettings s left join fetch s.updatedBy")
    Optional<InventorySettings> findCurrent();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from InventorySettings s")
    Optional<InventorySettings> findCurrentForUpdate();

    void flush();
}
