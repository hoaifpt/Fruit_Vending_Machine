package com.fruitmachine.backend.product.entity;

import com.fruitmachine.backend.product.enums.ProductStatus;
import com.fruitmachine.backend.common.entity.UpdatedEntity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Set;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "products")
@Getter
@Setter
@NoArgsConstructor
public class Product extends UpdatedEntity {
    @Column(name = "sku", length = 64, nullable = false, unique = true)
    private String sku;

    @Column(name = "name", length = 200, nullable = false)
    private String name;

    @Column(name = "description", columnDefinition = "text")
    private String description;

    @Column(name = "price", precision = 12, scale = 2, nullable = false)
    private BigDecimal price;

    /** Legacy external URL typed by Admin (deprecated by issue #80; shown only when no uploaded image exists). */
    @Column(name = "image_url", length = 2048)
    private String imageUrl;

    /** Issue #80: uploaded image in the public catalog container; null = none. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "image_media_id")
    private com.fruitmachine.backend.media.entity.MediaFile imageMedia;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", length = 16, nullable = false)
    private ProductStatus status = ProductStatus.ACTIVE;

    @OneToMany(mappedBy = "product", fetch = FetchType.LAZY)
    @Setter(AccessLevel.NONE)
    private Set<ProductBatch> batches = new HashSet<>();

    /** Issue #166: optimistic version the forms send back (stale -> 409 STALE_VERSION); every change bumps it. */
    @jakarta.persistence.Version
    @jakarta.persistence.Column(name = "version", nullable = false)
    @lombok.Setter(lombok.AccessLevel.NONE)
    private Long version;
}
