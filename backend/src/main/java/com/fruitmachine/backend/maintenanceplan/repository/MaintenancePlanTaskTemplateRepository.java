package com.fruitmachine.backend.maintenanceplan.repository;

import com.fruitmachine.backend.maintenanceplan.entity.MaintenancePlanTaskTemplate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MaintenancePlanTaskTemplateRepository extends JpaRepository<MaintenancePlanTaskTemplate, UUID> {
    @Query("select t from MaintenancePlanTaskTemplate t where t.planId = :planId order by t.slotId, t.type")
    List<MaintenancePlanTaskTemplate> findByPlan(@Param("planId") UUID planId);

    @Query("select t from MaintenancePlanTaskTemplate t where t.planId in :planIds order by t.planId, t.slotId, t.type")
    List<MaintenancePlanTaskTemplate> findByPlanIds(@Param("planIds") Collection<UUID> planIds);

    @Modifying(flushAutomatically = true, clearAutomatically = false)
    @Query("delete from MaintenancePlanTaskTemplate t where t.planId = :planId")
    int deleteByPlan(@Param("planId") UUID planId);
}
