package com.fruitmachine.backend.machine.entity;

import com.fruitmachine.backend.inventory.entity.InventoryItem;
import com.fruitmachine.backend.machine.enums.SlotStatus;
import com.fruitmachine.backend.common.entity.UpdatedEntity;

import jakarta.persistence.*;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "machine_slots", uniqueConstraints = {
    @UniqueConstraint(columnNames = {"machine_id", "slot_code"}),
    @UniqueConstraint(columnNames = {"id", "machine_id"})
})
@Getter
@Setter
@NoArgsConstructor
public class MachineSlot extends UpdatedEntity {
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "machine_id", nullable = false)
    private Machine machine;

    @Column(name = "machine_id", nullable = false, insertable = false, updatable = false)
    @Setter(AccessLevel.NONE)
    private UUID machineId;

    @Column(name = "slot_code", length = 32, nullable = false)
    private String slotCode;

    @Column(name = "capacity", nullable = false)
    private Integer capacity;

    /** Issue #110: null = the machine's threshold, else the system default (ThresholdResolver). */
    @Column(name = "low_stock_threshold")
    private Integer lowStockThreshold;

    /** Issue #110: bowls the column should hold after a refill; null = capacity. */
    @Column(name = "refill_target")
    private Integer refillTarget;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", length = 16, nullable = false)
    private SlotStatus status = SlotStatus.ACTIVE;

    /** Issue #64: the upper (refill) gate is open after MAINTENANCE_OPEN_REFILL completed; such a slot never sells. */
    @Column(name = "refill_gate_open", nullable = false)
    private boolean refillGateOpen;

    /** Issue #91: both gates are open after MAINTENANCE_EMPTY_COLUMN completed, until CLOSE_COLUMN; no command but CLOSE_COLUMN or RESET runs. */
    @Column(name = "column_open", nullable = false)
    private boolean columnOpen;

    @Column(name = "column_opened_at", columnDefinition = "timestamptz")
    private java.time.Instant columnOpenedAt;

    @Column(name = "column_open_reminded_at", columnDefinition = "timestamptz")
    private java.time.Instant columnOpenRemindedAt;

    @OneToMany(mappedBy = "slot", fetch = FetchType.LAZY)
    @Setter(AccessLevel.NONE)
    private Set<InventoryItem> inventoryItems = new HashSet<>();
}
