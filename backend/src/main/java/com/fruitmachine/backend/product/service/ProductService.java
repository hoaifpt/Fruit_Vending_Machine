package com.fruitmachine.backend.product.service;

import com.fruitmachine.backend.common.request.OptionQuery;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.media.entity.MediaFile;
import com.fruitmachine.backend.media.enums.MediaKind;
import com.fruitmachine.backend.media.service.MediaAudit;
import com.fruitmachine.backend.media.service.MediaService;
import com.fruitmachine.backend.product.dto.*;
import com.fruitmachine.backend.product.entity.Product;
import com.fruitmachine.backend.product.enums.ProductStatus;
import com.fruitmachine.backend.product.mapper.ProductMapper;
import com.fruitmachine.backend.product.repository.ProductRepository;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import jakarta.persistence.criteria.Predicate;
import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import com.fruitmachine.backend.security.permission.Permissions;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
@Validated
public class ProductService {
    public static final String AUDIT_IMAGE_UPDATED = "PRODUCT_IMAGE_UPDATED";
    public static final String AUDIT_IMAGE_REMOVED = "PRODUCT_IMAGE_REMOVED";
    private static final Set<String> SORT_FIELDS = Set.of("id", "sku", "name", "price", "status", "createdAt", "updatedAt");
    private final ProductRepository products;
    private final ProductMapper mapper;
    private final com.fruitmachine.backend.common.time.BusinessCalendar calendar;
    private final MediaService media;
    private final MediaAudit audit;
    private final com.fruitmachine.backend.audit.service.AuditWriter auditWriter;
    private final ApplicationEventPublisher events;

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_PRODUCT_READ)
    public ProductPageResponse listProducts(int page, int size, ProductStatus status, String search, String sort) {
        if (page < 0 || size < 1 || size > 100) {
            throw new BadRequestException("Page must be nonnegative and size must be between 1 and 100");
        }
        String needle = search == null ? "" : search.strip().toLowerCase(Locale.ROOT);
        if (needle.length() > 200) throw new BadRequestException("Search must not exceed 200 characters");
        var result = products.findAll((root, query, cb) -> {
            var predicates = new ArrayList<Predicate>();
            if (status != null) predicates.add(cb.equal(root.get("status"), status));
            if (!needle.isEmpty()) {
                // LOCATE gives literal substring semantics: '%' and '_' are not wildcard input.
                predicates.add(cb.or(cb.greaterThan(cb.locate(cb.lower(root.get("name")), needle), 0),
                        cb.greaterThan(cb.locate(cb.lower(root.get("sku")), needle), 0)));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        }, PageRequest.of(page, size, approvedSort(sort)));
        return new ProductPageResponse(result.getContent().stream().map(mapper::toResponse).toList(),
                page, size, result.getTotalElements(), result.getTotalPages());
    }

    /** Issue #107: at most 20 products for a select box. */
    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_PRODUCT_READ)
    public java.util.List<ProductOptionResponse> options(String q, boolean includeInactive) {
        return products.findOptions(OptionQuery.needle(q), includeInactive, OptionQuery.LIMIT);
    }

    private Sort approvedSort(String input) {
        String[] parts = (input == null ? "createdAt,desc" : input).split(",", -1);
        if (parts.length > 2 || !SORT_FIELDS.contains(parts[0])
                || (parts.length == 2 && !Set.of("asc", "desc").contains(parts[1].toLowerCase(Locale.ROOT)))) {
            throw new BadRequestException("Invalid product sort; use an approved field and asc or desc");
        }
        Sort result = Sort.by(parts.length == 2 && parts[1].equalsIgnoreCase("desc") ? Sort.Direction.DESC : Sort.Direction.ASC, parts[0]);
        return parts[0].equals("id") ? result : result.and(Sort.by("id"));
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_PRODUCT_READ)
    public ProductResponse getProduct(UUID id) {
        return mapper.toResponse(products.findById(id).orElseThrow(this::notFound));
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_PRODUCT_WRITE)
    public ProductResponse createProduct(@Valid CreateProductRequest request) {
        String sku = request.sku() != null ? request.sku()
                : com.fruitmachine.backend.common.code.GeneratedCode.free("SP", calendar.today(), products::existsBySku);
        if (request.sku() != null && products.existsBySku(sku)) throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.DUPLICATE, java.util.Map.of("field", "sku"), "SKU is already in use");
        Product product = new Product();
        product.setSku(sku);
        product.setName(request.name());
        product.setDescription(request.description());
        product.setPrice(request.price());
        product.setImageUrl(request.imageUrl());
        product.setStatus(ProductStatus.ACTIVE);
        Product saved = products.saveAndFlush(product);
        // Issue #137.
        auditWriter.write(com.fruitmachine.backend.audit.service.AuditActions.PRODUCT_CREATED, com.fruitmachine.backend.audit.service.AuditActions.PRODUCT, saved.getId(), null, com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                .put("sku", saved.getSku()).put("name", saved.getName()).put("price", saved.getPrice().toPlainString()).put("status", saved.getStatus().name()));
        // No CATALOG: nothing to sell yet.
        changed(saved.getId());
        return mapper.toResponse(saved);
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_PRODUCT_WRITE)
    public ProductResponse updateProduct(UUID id, @Valid UpdateProductRequest request) {
        Product product = products.findForUpdateById(id).orElseThrow(this::notFound);
        com.fruitmachine.backend.common.error.Versions.require(request.version(), com.fruitmachine.backend.common.error.Versions.of(product.getVersion()));
        // Issue #137: the changed fields only (the image address is not audited).
        var before = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        var after = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        if (!java.util.Objects.equals(product.getName(), request.name())) { before.put("name", product.getName()); after.put("name", request.name()); }
        if (product.getPrice() == null || request.price() == null || product.getPrice().compareTo(request.price()) != 0) {
            before.put("price", product.getPrice() == null ? null : product.getPrice().toPlainString());
            after.put("price", request.price() == null ? null : request.price().toPlainString());
        }
        if (!java.util.Objects.equals(product.getDescription(), request.description())) {
            before.put("description", com.fruitmachine.backend.audit.service.AuditWriter.text(product.getDescription()));
            after.put("description", com.fruitmachine.backend.audit.service.AuditWriter.text(request.description()));
        }
        product.setName(request.name());
        product.setDescription(request.description());
        product.setPrice(request.price());
        product.setImageUrl(request.imageUrl());
        products.flush();
        auditWriter.write(com.fruitmachine.backend.audit.service.AuditActions.PRODUCT_UPDATED, com.fruitmachine.backend.audit.service.AuditActions.PRODUCT, product.getId(), before, after);
        changedWithCatalog(id);
        return mapper.toResponse(product);
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_PRODUCT_WRITE)
    public ProductResponse updateStatus(UUID id, @Valid UpdateProductStatusRequest request) {
        Product product = products.findForUpdateById(id).orElseThrow(this::notFound);
        com.fruitmachine.backend.common.error.Versions.require(request.version(), com.fruitmachine.backend.common.error.Versions.of(product.getVersion()));
        ProductStatus before = product.getStatus();
        product.setStatus(request.status());
        products.flush();
        // Issue #137.
        auditWriter.write(com.fruitmachine.backend.audit.service.AuditActions.PRODUCT_STATUS_CHANGED, com.fruitmachine.backend.audit.service.AuditActions.PRODUCT, product.getId(), com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("status", before.name()),
                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("status", product.getStatus().name()));
        changedWithCatalog(id);
        return mapper.toResponse(product);
    }

    /** Issue #80: stores a new image (validated before the row lock); the previous one is soft-deleted. */
    @Transactional
    @PreAuthorize(Permissions.HAS_PRODUCT_WRITE)
    public ProductResponse replaceImage(UUID id, MultipartFile file) {
        return replaceImage(id, file, null);
    }

    /** Issue #166: {@code version} from the form (null: no check), checked under the row lock before the image is stored. */
    @Transactional
    @PreAuthorize(Permissions.HAS_PRODUCT_WRITE)
    public ProductResponse replaceImage(UUID id, MultipartFile file, Long version) {
        var image = media.prepare(file, "file");
        Product product = products.findForUpdateById(id).orElseThrow(this::notFound);
        com.fruitmachine.backend.common.error.Versions.require(version, com.fruitmachine.backend.common.error.Versions.of(product.getVersion()));
        MediaFile previous = product.getImageMedia();
        MediaFile stored = media.store(MediaKind.PRODUCT_IMAGE, image, id, MediaAudit.actorId());
        product.setImageMedia(stored);
        media.softDelete(previous);
        products.flush();
        audit.write(AUDIT_IMAGE_UPDATED, "Product", id, MediaAudit.describe(previous), MediaAudit.describe(stored));
        changedWithCatalog(id);
        return mapper.toResponse(product);
    }

    /** Issue #80: removes the uploaded image (soft delete); the legacy imageUrl text is not touched. No image = no change. */
    @Transactional
    @PreAuthorize(Permissions.HAS_PRODUCT_WRITE)
    public ProductResponse removeImage(UUID id) {
        return removeImage(id, null);
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_PRODUCT_WRITE)
    public ProductResponse removeImage(UUID id, Long version) {
        Product product = products.findForUpdateById(id).orElseThrow(this::notFound);
        com.fruitmachine.backend.common.error.Versions.require(version, com.fruitmachine.backend.common.error.Versions.of(product.getVersion()));
        MediaFile previous = product.getImageMedia();
        if (previous != null) {
            product.setImageMedia(null);
            media.softDelete(previous);
            products.flush();
            audit.write(AUDIT_IMAGE_REMOVED, "Product", id, MediaAudit.describe(previous), null);
            changedWithCatalog(id);
        }
        return mapper.toResponse(product);
    }

    /** Issue #187: any machine may sell the product: every kiosk reloads its catalog. */
    private void changedWithCatalog(UUID productId) {
        changed(productId);
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.CATALOG, null, null));
    }

    /** Issue #189: open product and batch screens reload. */
    private void changed(UUID productId) {
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.PRODUCT, productId, null));
    }

    private ResourceNotFoundException notFound() {
        return new ResourceNotFoundException("Product not found");
    }
}
