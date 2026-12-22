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

    /** Issue #118: the gates as the last confirmed command (or BOOT) left them; changed through {@link #setGates} only. */
    @Column(name = "lower_open", nullable = false)
    @Setter(AccessLevel.NONE)
    private boolean lowerOpen;

    @Column(name = "upper_open", nullable = false)
    @Setter(AccessLevel.NONE)
    private boolean upperOpen;

    /** When the first of the gates that are open now was opened; null while both are closed. */
    @Column(name = "gates_opened_at", columnDefinition = "timestamptz")
    @Setter(AccessLevel.NONE)
    private java.time.Instant gatesOpenedAt;

    @Column(name = "gates_open_reminded_at", columnDefinition = "timestamptz")
    private java.time.Instant gatesOpenRemindedAt;

    /** Issue #118: false when the selling position is empty although the column holds bowls: not sellable until FEED_ONE. */
    @Column(name = "head_ready", nullable = false)
    private boolean headReady = true;

    public boolean anyGateOpen() {
        return lowerOpen || upperOpen;
    }

    public void setGates(boolean lower, boolean upper, java.time.Instant now) {
        lowerOpen = lower;
        upperOpen = upper;
        if (!lower && !upper) {
            gatesOpenedAt = null;
            gatesOpenRemindedAt = null;
        } else if (gatesOpenedAt == null) {
            gatesOpenedAt = now;
        }
    }

    /** e.g. "A (lower, upper)", for messages. */
    public String describeGates() {
        return slotCode + " (" + (lowerOpen && upperOpen ? "lower, upper" : lowerOpen ? "lower" : upperOpen ? "upper" : "closed") + ")";
    }

    @OneToMany(mappedBy = "slot", fetch = FetchType.LAZY)
    @Setter(AccessLevel.NONE)
    private Set<InventoryItem> inventoryItems = new HashSet<>();

    /**
     * Issue #166: bumped only by edits through the API ({@code bumpEditVersion} under the row lock); presence, gate, head and firmware writes
     * never touch it (not insertable or updatable, so a stale entity cannot write it back).
     */
    @jakarta.persistence.Column(name = "edit_version", nullable = false, insertable = false, updatable = false)
    private long editVersion;
}
