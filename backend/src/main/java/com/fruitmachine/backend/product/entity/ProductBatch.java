package com.fruitmachine.backend.product.entity;

import com.fruitmachine.backend.common.entity.CreatedEntity;
import com.fruitmachine.backend.inventory.entity.InventoryItem;
import com.fruitmachine.backend.user.entity.User;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "product_batches")
@Getter
@Setter
@NoArgsConstructor
public class ProductBatch extends CreatedEntity {
    @Column(name = "batch_code", length = 64, nullable = false, unique = true)
    private String batchCode;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_id", nullable = false)
    private Product product;

    @Column(name = "manufactured_at", columnDefinition = "timestamptz", nullable = false)
    private Instant manufacturedAt;

    @Column(name = "expires_at", columnDefinition = "timestamptz", nullable = false)
    private Instant expiresAt;

    @Column(name = "quantity", nullable = false)
    private Integer quantity;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by")
    private User createdBy;

    /** Issue #114: taken off sale by an Admin: not sold, not suggested, not loadable until unblocked. */
    @Column(name = "sale_blocked", nullable = false)
    private boolean saleBlocked;

    @Column(name = "sale_blocked_at", columnDefinition = "timestamptz")
    private Instant saleBlockedAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "sale_blocked_by")
    private User saleBlockedBy;

    @Column(name = "sale_block_reason", length = 500)
    private String saleBlockReason;

    @OneToMany(mappedBy = "batch", fetch = FetchType.LAZY)
    @Setter(AccessLevel.NONE)
    private Set<InventoryItem> inventoryItems = new HashSet<>();

    /** Issue #166: optimistic version the forms send back (stale -> 409 STALE_VERSION); every change bumps it. */
    @jakarta.persistence.Version
    @jakarta.persistence.Column(name = "version", nullable = false)
    @lombok.Setter(lombok.AccessLevel.NONE)
    private Long version;
}
