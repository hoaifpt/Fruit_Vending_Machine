package com.fruitmachine.backend.product.batch.service;

import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import java.util.Map;

import com.fruitmachine.backend.common.request.OptionQuery;
import com.fruitmachine.backend.common.exception.*;
import com.fruitmachine.backend.product.batch.dto.*;
import com.fruitmachine.backend.product.batch.mapper.ProductBatchMapper;
import com.fruitmachine.backend.product.batch.repository.ProductBatchRepository;
import com.fruitmachine.backend.product.entity.ProductBatch;
import com.fruitmachine.backend.product.enums.ProductStatus;
import com.fruitmachine.backend.product.repository.ProductRepository;
import com.fruitmachine.backend.security.user.AuthenticatedUser;
import com.fruitmachine.backend.user.repository.UserRepository;
import jakarta.validation.Valid;
import java.time.Clock;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.*;
import com.fruitmachine.backend.security.permission.Permissions;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

@Service @RequiredArgsConstructor @Validated
public class ProductBatchService {
    private static final Set<String> SORT_FIELDS = Set.of("id", "batchCode", "manufacturedAt", "expiresAt", "quantity", "createdAt");
    private final ProductBatchRepository batches;
    private final ProductRepository products;
    private final UserRepository users;
    private final ProductBatchMapper mapper;
    private final Clock clock;
    private final com.fruitmachine.backend.common.time.BusinessCalendar calendar;
    private final com.fruitmachine.backend.media.service.MediaAudit audit;
    private final com.fruitmachine.backend.audit.service.AuditWriter auditWriter;
    private final org.springframework.context.ApplicationEventPublisher events;
    public static final String AUDIT_BLOCKED = "BATCH_SALE_BLOCKED", AUDIT_UNBLOCKED = "BATCH_SALE_UNBLOCKED";
    public static final String ALREADY_BLOCKED = "BATCH_ALREADY_BLOCKED", NOT_BLOCKED = "BATCH_NOT_BLOCKED";

    @Transactional @PreAuthorize(Permissions.HAS_BATCH_CREATE)
    public ProductBatchResponse createBatch(@Valid CreateProductBatchRequest request) {
        String code = request.batchCode() != null ? request.batchCode()
                : com.fruitmachine.backend.common.code.GeneratedCode.free("LO", calendar.today(), batches::existsByBatchCode);
        if (request.batchCode() != null && batches.existsByBatchCode(code)) throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.DUPLICATE, Map.of("field", "batchCode"), "Batch code is already in use");
        // Serialize with existing catalog writes so ACTIVE validation cannot race deactivation.
        var product = products.findForUpdateById(request.productId()).orElseThrow(() -> new ResourceNotFoundException(com.fruitmachine.backend.common.error.ErrorCode.PRODUCT_NOT_FOUND, Map.of(), "Product not found"));
        if (product.getStatus() != ProductStatus.ACTIVE) throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.PRODUCT_INACTIVE, Map.of(), "Product must be ACTIVE to create a batch");
        // Issue #147: codes for the frontend's sentences.
        if (!request.expiresAt().isAfter(request.manufacturedAt()))
            throw new BadRequestException(com.fruitmachine.backend.common.error.ErrorCode.EXPIRY_BEFORE_MANUFACTURE, Map.of(), "Expiration must be after preparation time",
                    java.util.List.of(com.fruitmachine.backend.common.error.FieldErrorItem.of("expiresAt", com.fruitmachine.backend.common.error.ErrorCode.EXPIRY_BEFORE_MANUFACTURE, "Expiration must be after preparation time")));
        if (!request.expiresAt().isAfter(clock.instant()))
            throw new BadRequestException(com.fruitmachine.backend.common.error.ErrorCode.BATCH_EXPIRED, Map.of("expiresAt", request.expiresAt().toString()), "Batch must not already be expired",
                    java.util.List.of(com.fruitmachine.backend.common.error.FieldErrorItem.of("expiresAt", com.fruitmachine.backend.common.error.ErrorCode.BATCH_EXPIRED, Map.of("expiresAt", request.expiresAt().toString()), "Batch must not already be expired")));
        var principal = (AuthenticatedUser) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        var creator = users.findById(principal.getId()).orElseThrow(() -> new ResourceNotFoundException("Creator not found"));
        var batch = new ProductBatch();
        batch.setBatchCode(code); batch.setProduct(product);
        batch.setManufacturedAt(request.manufacturedAt()); batch.setExpiresAt(request.expiresAt());
        batch.setQuantity(request.quantity()); batch.setCreatedBy(creator);
        var saved = batches.saveAndFlush(batch);
        // Issue #137.
        auditWriter.write(com.fruitmachine.backend.audit.service.AuditActions.BATCH_CREATED, com.fruitmachine.backend.audit.service.AuditActions.PRODUCT_BATCH, saved.getId(), null, com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                .put("batchCode", saved.getBatchCode()).put("productId", product.getId().toString()).put("manufacturedAt", saved.getManufacturedAt().toString())
                .put("expiresAt", saved.getExpiresAt().toString()).put("quantity", saved.getQuantity()));
        changed(saved.getId());
        return mapper.toResponse(saved);
    }

    @Transactional(readOnly = true) @PreAuthorize(Permissions.HAS_BATCH_READ)
    public ProductBatchPageResponse listBatches(int page, int size, UUID productId, String sort) {
        if (page < 0 || size < 1 || size > 100) throw new BadRequestException("Page must be nonnegative and size must be between 1 and 100");
        var pageable = PageRequest.of(page, size, approvedSort(sort));
        var result = productId == null ? batches.findAll(pageable) : batches.findByProductId(productId, pageable);
        return new ProductBatchPageResponse(result.getContent().stream().map(mapper::toResponse).toList(), page, size, result.getTotalElements(), result.getTotalPages());
    }
    /** Issue #107: at most 20 batches for a select box, the first to expire first. */
    @Transactional(readOnly = true) @PreAuthorize(Permissions.HAS_BATCH_READ)
    public java.util.List<ProductBatchOptionResponse> options(UUID productId, String q, boolean includeExpired, boolean includeInactive) {
        return batches.findOptions(productId == null, productId, OptionQuery.needle(q), includeExpired, includeInactive, clock.instant(), OptionQuery.LIMIT);
    }
    /** Issue #114: takes the batch off sale, for the current user; the caller has checked the permission. An order that already reserved a bowl keeps it. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public ProductBatch blockSale(UUID id, String reason) {
        var batch = batches.findForUpdateById(id).orElseThrow(() -> new ResourceNotFoundException("Product batch not found"));
        if (batch.isSaleBlocked()) throw new ConflictException(ALREADY_BLOCKED + ": the batch is already off sale");
        batch.setSaleBlocked(true);
        batch.setSaleBlockedAt(clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        batch.setSaleBlockedBy(users.getReferenceById(com.fruitmachine.backend.media.service.MediaAudit.actorId()));
        batch.setSaleBlockReason(reason);
        batches.flush();
        audit.write(AUDIT_BLOCKED, "ProductBatch", id, null, node(batch, reason));
        saleChanged(id);
        return batch;
    }

    /** Issue #114: sold again. Work orders already created to take its bowls out are not touched. */
    @Transactional @PreAuthorize(Permissions.HAS_PRODUCT_WRITE)
    public ProductBatchResponse unblockSale(UUID id, @Valid com.fruitmachine.backend.product.batch.dto.UnblockBatchSaleRequest request) {
        var batch = batches.findForUpdateById(id).orElseThrow(() -> new ResourceNotFoundException("Product batch not found"));
        com.fruitmachine.backend.common.error.Versions.require(request.version(), com.fruitmachine.backend.common.error.Versions.of(batch.getVersion()));
        if (!batch.isSaleBlocked()) throw new ConflictException(NOT_BLOCKED + ": the batch is on sale");
        var before = node(batch, batch.getSaleBlockReason());
        batch.setSaleBlocked(false);
        batch.setSaleBlockedAt(null);
        batch.setSaleBlockedBy(null);
        batch.setSaleBlockReason(null);
        batches.flush();
        audit.write(AUDIT_UNBLOCKED, "ProductBatch", id, before, node(batch, request.note()));
        saleChanged(id);
        return mapper.toResponse(batch);
    }

    /** Issue #185: the batch may be in many columns of many machines: "reload the stock". */
    private void saleChanged(UUID batchId) {
        changed(batchId);
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.INVENTORY, null, null));
    }

    /** Issue #189: open batch screens reload. */
    private void changed(UUID batchId) {
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.BATCH, batchId, null));
    }

    private static com.fasterxml.jackson.databind.node.ObjectNode node(ProductBatch batch, String reason) {
        return com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("batchCode", batch.getBatchCode()).put("saleBlocked", batch.isSaleBlocked()).put("reason", reason);
    }
    private Sort approvedSort(String input) {
        String[] parts = (input == null ? "createdAt,desc" : input).split(",", -1);
        if (parts.length > 2 || !SORT_FIELDS.contains(parts[0]) ||
                (parts.length == 2 && !Set.of("asc", "desc").contains(parts[1].toLowerCase(Locale.ROOT))))
            throw new BadRequestException("Invalid batch sort; use an approved field and asc or desc");
        var result = Sort.by(parts.length == 2 && parts[1].equalsIgnoreCase("desc") ? Sort.Direction.DESC : Sort.Direction.ASC, parts[0]);
        return parts[0].equals("id") ? result : result.and(Sort.by("id"));
    }
    @Transactional(readOnly = true) @PreAuthorize(Permissions.HAS_BATCH_READ)
    public ProductBatchResponse getBatch(UUID id) {
        return mapper.toResponse(batches.findById(id).orElseThrow(() -> new ResourceNotFoundException("Product batch not found")));
    }
}
