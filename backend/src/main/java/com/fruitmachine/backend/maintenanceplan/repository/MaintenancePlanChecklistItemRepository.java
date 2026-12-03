package com.fruitmachine.backend.maintenanceplan.repository;

import com.fruitmachine.backend.maintenanceplan.entity.MaintenancePlanChecklistItem;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MaintenancePlanChecklistItemRepository extends JpaRepository<MaintenancePlanChecklistItem, UUID> {
    List<MaintenancePlanChecklistItem> findByPlanIdOrderByPosition(UUID planId);

    @Query("select i from MaintenancePlanChecklistItem i where i.planId in :planIds order by i.planId, i.position")
    List<MaintenancePlanChecklistItem> findByPlanIds(@Param("planIds") Collection<UUID> planIds);

    @Modifying(flushAutomatically = true, clearAutomatically = false)
    @Query("delete from MaintenancePlanChecklistItem i where i.planId = :planId")
    int deleteByPlan(@Param("planId") UUID planId);
}
