package com.fruitmachine.backend.workorder.task.entity;

import com.fruitmachine.backend.common.entity.UpdatedEntity;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskStatus;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Issue #93 (V32): one per-slot job of a work order. Never deleted once a removal or command refers to it. */
@Entity
@Table(name = "work_order_tasks")
@Getter
@Setter
@NoArgsConstructor
public class WorkOrderTask extends UpdatedEntity {
    @Column(name = "work_order_id", nullable = false, updatable = false)
    private UUID workOrderId;

    @Column(name = "machine_id", nullable = false, updatable = false)
    private UUID machineId;

    @Column(name = "slot_id", nullable = false, updatable = false)
    private UUID slotId;

    // Read-only navigation: (slot_id, machine_id) owns the composite FK.
    @ManyToOne(fetch = FetchType.LAZY)
    @Setter(AccessLevel.NONE)
    @JoinColumn(name = "slot_id", insertable = false, updatable = false)
    private MachineSlot slot;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "type", length = 16, nullable = false, updatable = false)
    private WorkOrderTaskType type;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", length = 16, nullable = false)
    private WorkOrderTaskStatus status = WorkOrderTaskStatus.OPEN;

    /** Issue #118, REMOVE only: EXPIRED, DAMAGED or BATCH_BLOCKED, the default reason and the condition of the task; null: every bowl. */
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "reason_hint", length = 32, updatable = false)
    private com.fruitmachine.backend.maintenance.enums.MaintenanceReason reasonHint;

    @Column(name = "instructions", length = 500)
    private String instructions;

    @Column(name = "removed_count", nullable = false)
    private int removedCount;

    @Column(name = "skip_reason", length = 500)
    private String skipReason;

    @Column(name = "done_at", columnDefinition = "timestamptz")
    private Instant doneAt;

    /** Issue #125: the count the result was compared with (when read for an OPEN task, computed instead). */
    @Column(name = "expected_count")
    private Integer expectedCount;

    /** Issue #125: bowls the person took out, entered once through the result. */
    @Column(name = "reported_count")
    private Integer reportedCount;

    @Column(name = "result_note", length = 500)
    private String resultNote;

    /** Issue #125, REMOVE_DAMAGED: damaged bowls found before the column is opened. */
    @Column(name = "inspected_count")
    private Integer inspectedCount;

    @Column(name = "inspection_note", length = 500)
    private String inspectionNote;

    @Column(name = "inspected_at", columnDefinition = "timestamptz")
    private Instant inspectedAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "inspected_by")
    private User inspectedBy;

    /** Issue #125: the sensor counted another number than the result. Never blocks. */
    @Column(name = "count_mismatch", nullable = false)
    private boolean countMismatch;

    /**
     * REMOVE_DAMAGED of damaged bowls (not a blocked batch). Issue #158 (RUN-11): the inspection is optional; the result is compared with it,
     * else with the sensor count of the lower-gate closes.
     */
    public boolean damagedBowls() {
        return type == WorkOrderTaskType.REMOVE_DAMAGED && reasonHint != com.fruitmachine.backend.maintenance.enums.MaintenanceReason.BATCH_BLOCKED;
    }

    /** NULL with doneAt: met automatically. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "done_by")
    private User doneBy;

    /** NULL: added by the system. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by", updatable = false)
    private User createdBy;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;
}
