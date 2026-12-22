package com.fruitmachine.backend.maintenance.entity;

import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import java.util.ArrayList;
import java.util.List;
import com.fruitmachine.backend.common.entity.UpdatedEntity;
import com.fruitmachine.backend.inventory.entity.InventoryItem;
import com.fruitmachine.backend.machine.entity.Machine;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.maintenance.enums.MaintenanceCommandStatus;
import com.fruitmachine.backend.maintenance.enums.MaintenanceOperation;
import com.fruitmachine.backend.maintenance.enums.MaintenanceReason;
import com.fruitmachine.backend.maintenance.enums.ReconciliationOutcome;
import com.fruitmachine.backend.user.entity.User;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** One maintenance command (V19). Written by MaintenanceCommandService only; never deleted. */
@Entity
@Table(name = "maintenance_commands")
@Getter
@Setter
@NoArgsConstructor
public class MaintenanceCommand extends UpdatedEntity {
    @Column(name = "command_code", length = 39, nullable = false, unique = true)
    private String commandCode;

    @Column(name = "machine_id", nullable = false)
    private UUID machineId;

    @ManyToOne(fetch = FetchType.LAZY)
    @Setter(AccessLevel.NONE)
    @JoinColumn(name = "machine_id", insertable = false, updatable = false)
    private Machine machine;

    @Column(name = "slot_id")
    private UUID slotId;

    // Read-only navigation: slot_id with machine_id owns the composite FK.
    @ManyToOne(fetch = FetchType.LAZY)
    @Setter(AccessLevel.NONE)
    @JoinColumn(name = "slot_id", insertable = false, updatable = false)
    private MachineSlot slot;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "operation", length = 24, nullable = false)
    private MaintenanceOperation operation;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", length = 24, nullable = false)
    private MaintenanceCommandStatus status = MaintenanceCommandStatus.PENDING;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "reason", length = 24)
    private MaintenanceReason reason;

    @Column(name = "note", length = 500)
    private String note;

    /** REMOVE_ITEM (history): the head bowl when the command was created. */
    @Column(name = "target_inventory_item_id")
    private UUID targetInventoryItemId;

    @ManyToOne(fetch = FetchType.LAZY)
    @Setter(AccessLevel.NONE)
    @JoinColumn(name = "target_inventory_item_id", insertable = false, updatable = false)
    private InventoryItem targetItem;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "requested_by", nullable = false)
    private User requestedBy;

    /** Issue #68: the work order this command serves (e.g. removing old bowls during a restock). */
    @Column(name = "work_order_id")
    private UUID workOrderId;

    @Column(name = "idempotency_key", length = 64, nullable = false)
    private String idempotencyKey;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "sent_at", columnDefinition = "timestamptz")
    private Instant sentAt;

    @Column(name = "accepted_at", columnDefinition = "timestamptz")
    private Instant acceptedAt;

    @Column(name = "finished_at", columnDefinition = "timestamptz")
    private Instant finishedAt;

    @Column(name = "failure_reason", length = 48)
    private String failureReason;

    /** Issue #118: bowls the person says were taken out, entered with CLOSE_LOWER / CLOSE_ALL; the ones really removed once it took effect. */
    @Column(name = "removed_count")
    private Integer removedCount;

    /** Issue #118: the sensor count, or the stock of the column, differs from what the person entered. Never blocks. */
    @Column(name = "count_mismatch", nullable = false)
    private boolean countMismatch;

    /** Issue #118: CLOSE_UPPER only, in loading order. */
    @OneToMany(fetch = FetchType.LAZY)
    @JoinColumn(name = "command_id", insertable = false, updatable = false)
    @OrderBy("position")
    @Setter(AccessLevel.NONE)
    @org.hibernate.annotations.BatchSize(size = 100)
    private List<MaintenanceCommandLoad> loads = new ArrayList<>();

    /** Issues #91, #118: closes only, the open they finish; null when the gate was reported open at BOOT or was closed already. */
    @Column(name = "parent_command_id")
    private UUID parentCommandId;

    /** Issue #93: the work order task the command was done for (null: legacy scope, a restock line, or a close without task). */
    @Column(name = "task_id")
    private UUID taskId;

    /** Issues #116, #118: CLOSE_LOWER (REMOVE_ITEM in history), the order whose customer gets the bowl. */
    @Column(name = "handed_to_order_id", updatable = false)
    private UUID handedToOrderId;

    /** Issue #91: closes of the lower gate only, bowls the machine's sensor counted while the column was open (informational). */
    @Column(name = "bowl_count")
    private Integer bowlCount;

    /** Issue #174: 0-based step of {@code operation.steps()} the machine works on now; advanced on each step COMPLETED. */
    @Column(name = "step_index", nullable = false)
    private short stepIndex;

    /** Issue #174: the current step is not sent before this time (FEED_ONE: the bowl falls while the upper gate stays open). */
    @Column(name = "step_due_at", columnDefinition = "timestamptz")
    private Instant stepDueAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reconciled_by")
    private User reconciledBy;

    @Column(name = "reconciled_at", columnDefinition = "timestamptz")
    private Instant reconciledAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "reconciliation_outcome", length = 16)
    private ReconciliationOutcome reconciliationOutcome;
}
