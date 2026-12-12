package com.fruitmachine.backend.product.repository;

import java.util.List;
import org.springframework.data.domain.Limit;
import com.fruitmachine.backend.product.entity.Product;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ProductRepository extends JpaRepository<Product, UUID>, JpaSpecificationExecutor<Product> {
    boolean existsBySku(String sku);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Product p where p.id = :id")
    Optional<Product> findForUpdateById(@Param("id") UUID id);

    /** Shared lock: serializes with deactivation (PESSIMISTIC_WRITE) without blocking other orders. */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select p from Product p where p.id = :id")
    Optional<Product> findForShareById(@Param("id") UUID id);

    /** Issue #107: choices by SKU or name; INACTIVE products only on request. */
    @Query("""
            select new com.fruitmachine.backend.product.dto.ProductOptionResponse(p.id, p.sku, p.name, p.status) from Product p
            where (:includeInactive = true or p.status = com.fruitmachine.backend.product.enums.ProductStatus.ACTIVE)
              and (locate(:needle, lower(p.sku)) > 0 or locate(:needle, lower(p.name)) > 0) order by p.name, p.sku""")
    List<com.fruitmachine.backend.product.dto.ProductOptionResponse> findOptions(@Param("needle") String needle,
            @Param("includeInactive") boolean includeInactive, Limit limit);
}
