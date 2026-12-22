package com.fruitmachine.backend.maintenanceplan.entity;

import com.fruitmachine.backend.common.entity.UuidEntity;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType;
import jakarta.persistence.*;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Issue #93 (V32): one task template of a maintenance plan, copied into every work order the plan generates. */
@Entity
@Table(name = "maintenance_plan_task_templates")
@Getter
@Setter
@NoArgsConstructor
public class MaintenancePlanTaskTemplate extends UuidEntity {
    @Column(name = "plan_id", nullable = false, updatable = false)
    private UUID planId;

    @Column(name = "machine_id", nullable = false, updatable = false)
    private UUID machineId;

    @Column(name = "slot_id", nullable = false, updatable = false)
    private UUID slotId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "type", length = 16, nullable = false, updatable = false)
    private WorkOrderTaskType type;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "reason_hint", length = 32)
    private com.fruitmachine.backend.maintenance.enums.MaintenanceReason reasonHint;

    @Column(name = "instructions", length = 500)
    private String instructions;
}
