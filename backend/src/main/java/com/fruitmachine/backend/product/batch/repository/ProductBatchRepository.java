package com.fruitmachine.backend.product.batch.repository;

import java.util.List;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Limit;
import com.fruitmachine.backend.product.entity.ProductBatch;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;

public interface ProductBatchRepository extends JpaRepository<ProductBatch, UUID> {
    boolean existsByBatchCode(String batchCode);
    @Query("select b.product.id from ProductBatch b where b.id = :id")
    Optional<UUID> findProductIdById(@org.springframework.data.repository.query.Param("id") UUID id);
    @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from ProductBatch b where b.id = :id")
    Optional<ProductBatch> findForUpdateById(@org.springframework.data.repository.query.Param("id") UUID id);
    // Only a to-one fetch: database pagination stays intact without collection duplication.
    @Override @EntityGraph(attributePaths = "product")
    Page<ProductBatch> findAll(Pageable pageable);
    @EntityGraph(attributePaths = "product")
    Page<ProductBatch> findByProductId(UUID productId, Pageable pageable);
    @Override @EntityGraph(attributePaths = "product")
    Optional<ProductBatch> findById(UUID id);

    /** Issue #107: choices by batch code, the first to expire first. Expired batches and those of INACTIVE products only on request. */
    @Query("""
            select new com.fruitmachine.backend.product.batch.dto.ProductBatchOptionResponse(b.id, b.batchCode, p.id, b.expiresAt,
                b.quantity - (select count(i) from InventoryItem i where i.batch = b), b.saleBlocked)
            from ProductBatch b join b.product p
            where (:anyProduct = true or p.id = :productId) and (:includeExpired = true or b.expiresAt > :now)
              and (:includeInactive = true or p.status = com.fruitmachine.backend.product.enums.ProductStatus.ACTIVE)
              and locate(:needle, lower(b.batchCode)) > 0 order by b.expiresAt, b.batchCode""")
    List<com.fruitmachine.backend.product.batch.dto.ProductBatchOptionResponse> findOptions(@Param("anyProduct") boolean anyProduct,
            @Param("productId") UUID productId, @Param("needle") String needle, @Param("includeExpired") boolean includeExpired,
            @Param("includeInactive") boolean includeInactive, @Param("now") java.time.Instant now, Limit limit);

    interface Loadable {
        UUID getId(); long getRemaining();
    }

    /** Issue #118: batches of the product with bowls not loaded yet, on sale and valid beyond {@code after}, the first to expire first. */
    @Query("""
            select b.id as id, b.quantity - (select count(i) from InventoryItem i where i.batch = b) as remaining from ProductBatch b
            where b.product.id = :productId and b.saleBlocked = false and b.expiresAt > :after
              and (select count(i) from InventoryItem i where i.batch = b) < b.quantity order by b.expiresAt, b.batchCode""")
    List<Loadable> findLoadable(@Param("productId") UUID productId, @Param("after") java.time.Instant after, Limit limit);
}
