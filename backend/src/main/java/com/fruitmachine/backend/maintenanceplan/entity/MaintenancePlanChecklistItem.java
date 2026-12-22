package com.fruitmachine.backend.maintenanceplan.entity;

import com.fruitmachine.backend.common.entity.UuidEntity;
import jakarta.persistence.*;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Issue #82 (V28): one checklist template item of a maintenance plan, copied into every work order the plan generates. */
@Entity
@Table(name = "maintenance_plan_checklist_items")
@Getter
@Setter
@NoArgsConstructor
public class MaintenancePlanChecklistItem extends UuidEntity {
    @Column(name = "plan_id", nullable = false, updatable = false)
    private UUID planId;

    @Column(name = "position", nullable = false)
    private int position;

    @Column(name = "label", length = 200, nullable = false)
    private String label;

    @Column(name = "required", nullable = false)
    private boolean required = true;

    @Column(name = "photo_required", nullable = false)
    private boolean photoRequired;
}
