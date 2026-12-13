package com.fruitmachine.backend.maintenance.entity;

import com.fruitmachine.backend.common.entity.UuidEntity;
import com.fruitmachine.backend.product.entity.ProductBatch;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Issue #118: what the person loaded before a CLOSE_UPPER (V41); becomes stock when the command is COMPLETED or reconciled DONE. */
@Entity
@Table(name = "maintenance_command_loads")
@Getter
@Setter
@NoArgsConstructor
public class MaintenanceCommandLoad extends UuidEntity {
    @Column(name = "command_id", nullable = false, updatable = false)
    private UUID commandId;

    @Column(name = "restock_line_id", nullable = false, updatable = false)
    private UUID restockLineId;

    @Column(name = "batch_id", nullable = false, updatable = false)
    private UUID batchId;

    @ManyToOne(fetch = FetchType.LAZY)
    @Setter(AccessLevel.NONE)
    @JoinColumn(name = "batch_id", insertable = false, updatable = false)
    private ProductBatch batch;

    /** Loading order within the command. */
    @Column(name = "position", nullable = false, updatable = false)
    private int position;

    @Column(name = "quantity", nullable = false, updatable = false)
    private int quantity;

    @Column(name = "expiry_inversion_acknowledged", nullable = false, updatable = false)
    private boolean expiryInversionAcknowledged;
}
