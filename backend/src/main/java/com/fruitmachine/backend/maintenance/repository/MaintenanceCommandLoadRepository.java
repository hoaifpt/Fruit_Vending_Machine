package com.fruitmachine.backend.maintenance.repository;

import com.fruitmachine.backend.maintenance.entity.MaintenanceCommandLoad;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MaintenanceCommandLoadRepository extends JpaRepository<MaintenanceCommandLoad, UUID> {
    List<MaintenanceCommandLoad> findByCommandIdOrderByPosition(UUID commandId);
}
