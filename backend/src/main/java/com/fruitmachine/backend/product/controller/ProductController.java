package com.fruitmachine.backend.product.controller;

import java.util.List;
import com.fruitmachine.backend.common.response.ApiErrorResponse;
import com.fruitmachine.backend.common.response.ApiResponse;
import com.fruitmachine.backend.product.dto.*;
import com.fruitmachine.backend.product.enums.ProductStatus;
import com.fruitmachine.backend.product.service.ProductService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.net.URI;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import com.fruitmachine.backend.security.permission.Permissions;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(value = "/api/v1/products", produces = "application/json")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Products", description = "Management catalog. ACTIVE ADMIN/STAFF can read; ADMIN only can write. No public kiosk API.")
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Invalid parameters, validation failure or malformed/unknown JSON fields", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Missing/invalid/expired Bearer token or unavailable account", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Authenticated account lacks the required role", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "Unexpected server error; no internal details", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
})
public class ProductController {
    private final ProductService products;

    @GetMapping
    @PreAuthorize(Permissions.HAS_PRODUCT_READ)
    @Operation(operationId = "listProducts", summary = "List/search catalog products",
            description = "ADMIN or STAFF. Database pagination with combined optional status and case-insensitive literal substring search on name/SKU. "
                    + "Default page 0, size 20; maximum size 100. One sort field/direction using Spring conventions, default createdAt,desc; UUID ascending tie-break. "
                    + "Both statuses are visible by default; out-of-range pages are empty.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Paginated catalog products")
    public ResponseEntity<ApiResponse<ProductPageResponse>> list(
            @RequestParam(defaultValue = "0") @Min(0) @Parameter(description = "Zero-based page index.") int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) @Parameter(description = "Page size, 1 to 100.") int size,
            @RequestParam(required = false) @Parameter(description = "Optional ACTIVE or INACTIVE filter.") ProductStatus status,
            @RequestParam(required = false) @Size(max = 200) @Parameter(description = "Optional literal substring of name/SKU, case-insensitive, stripped; blank means no filter. Maximum 200 characters.") String search,
            @RequestParam(defaultValue = "createdAt,desc") @Parameter(description = "One approved field: id, sku, name, price, status, createdAt, updatedAt; optional asc/desc (asc when omitted). Example name,asc.") String sort) {
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(ApiResponse.success("Products retrieved", products.listProducts(page, size, status, search, sort)));
    }

    @GetMapping("/options")
    @PreAuthorize(Permissions.HAS_PRODUCT_READ)
    @Operation(operationId = "listProductOptions", summary = "Search products for a select box",
            description = "PRODUCT_READ. Issue #107: at most 20 products whose SKU or name contains q, by name. INACTIVE products only with includeInactive=true.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "At most 20 choices")
    public ResponseEntity<ApiResponse<List<ProductOptionResponse>>> options(
            @RequestParam(required = false) @Parameter(description = "Case-insensitive literal substring; empty: the first 20. Maximum 200 characters.") String q,
            @RequestParam(defaultValue = "false") @Parameter(description = "true: also INACTIVE ones (edit forms).") boolean includeInactive) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success("Options retrieved", products.options(q, includeInactive)));
    }

    @GetMapping("/{id}")
    @PreAuthorize(Permissions.HAS_PRODUCT_READ)
    @Operation(operationId = "getProduct", summary = "Get catalog product details",
            description = "ADMIN or STAFF. Returns catalog fields for an existing UUID, including INACTIVE products; no batch/inventory collections.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Catalog product"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Product not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<ProductResponse>> get(@PathVariable @Parameter(description = "Product UUID.") UUID id) {
        return success("Product retrieved", products.getProduct(id));
    }

    @PostMapping(consumes = "application/json")
    @PreAuthorize(Permissions.HAS_PRODUCT_WRITE)
    @Operation(operationId = "createProduct", summary = "Create catalog product",
            description = "ADMIN only. Creates ACTIVE product with stripped/uppercased unique SKU and positive BigDecimal price. "
                    + "Only sku/name/description/price/imageUrl are accepted. Status/id/timestamps/batch/inventory fields are rejected. "
                    + "Price is at most 9999999999.99 and two decimal places; no silent rounding. Database UNIQUE protects concurrent creates.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "ACTIVE product created; Location points to the product"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "SKU already exists or concurrent database uniqueness conflict", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<ProductResponse>> create(@Valid @RequestBody CreateProductRequest request) {
        var product = products.createProduct(request);
        return ResponseEntity.created(URI.create("/api/v1/products/" + product.id())).header("Cache-Control", "no-store")
                .body(ApiResponse.success("Product created", product));
    }

    @PutMapping(value = "/{id}", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_PRODUCT_WRITE)
    @Operation(operationId = "updateProduct", summary = "Replace catalog product fields",
            description = "ADMIN only. Replaces name/description/price/imageUrl. Omitted/null description/imageUrl clears them. "
                    + "SKU/status/id/timestamps are rejected. Does not rewrite historical order prices, payments or batches.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Updated catalog product"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Product not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<ProductResponse>> update(@PathVariable @Parameter(description = "Product UUID.") UUID id,
            @Valid @RequestBody UpdateProductRequest request) {
        return success("Product updated", products.updateProduct(id, request));
    }

    @PatchMapping(value = "/{id}/status", consumes = "application/json")
    @PreAuthorize(Permissions.HAS_PRODUCT_WRITE)
    @Operation(operationId = "updateProductStatus", summary = "Activate/deactivate catalog product",
            description = "ADMIN only. Sets ACTIVE or INACTIVE, preserving identity and all related history. INACTIVE disables future operational use, not deletion. "
                    + "Same-status requests are idempotent. No inventory/batch/order changes or hard deletion.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Product with current catalog status"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Product not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<ProductResponse>> status(@PathVariable @Parameter(description = "Product UUID.") UUID id,
            @Valid @RequestBody UpdateProductStatusRequest request) {
        return success("Product status updated", products.updateStatus(id, request));
    }

    @PutMapping(value = "/{id}/image", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize(Permissions.HAS_PRODUCT_WRITE)
    @Operation(operationId = "uploadProductImage", summary = "Upload or replace the product image",
            description = "ADMIN only. Issue #80, multipart/form-data with one part `file`: JPEG or PNG by content (declared type and file name are ignored), "
                    + "at most 10 MB and 25 megapixels. The EXIF orientation is applied, metadata (EXIF, GPS) removed, the image resized to at most 1600 px "
                    + "with a 400 px thumbnail and stored in the public catalog container under a new immutable name (cached for a year). "
                    + "The previous image is soft-deleted (blobs removed after 7 days). Audited as PRODUCT_IMAGE_UPDATED. The legacy imageUrl text is kept and shown again when no uploaded image exists.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Product with imageUrl and thumbnailUrl of the new image"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Product not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "413", description = "Request larger than the upload limit", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "MEDIA_STORAGE_UNAVAILABLE: blob storage unreachable; nothing changed", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<ProductResponse>> uploadImage(@PathVariable @Parameter(description = "Product UUID.") UUID id,
            @RequestPart("file") @Parameter(description = "JPEG or PNG image, at most 10 MB.") org.springframework.web.multipart.MultipartFile file,
            @org.springframework.web.bind.annotation.RequestParam(required = false) @Parameter(description = "Issue #166: version from the last read (query or form field); stale -> 409 STALE_VERSION. Omitted: no check.") Long version) {
        return success("Product image updated", products.replaceImage(id, file, version));
    }

    @DeleteMapping("/{id}/image")
    @PreAuthorize(Permissions.HAS_PRODUCT_WRITE)
    @Operation(operationId = "deleteProductImage", summary = "Remove the product image",
            description = "ADMIN only. Issue #80: removes the uploaded image (soft delete, blobs removed after 7 days); audited as PRODUCT_IMAGE_REMOVED. "
                    + "Idempotent: without an uploaded image nothing changes. The legacy imageUrl text is kept and shown again when no uploaded image exists.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Product without the uploaded image"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Product not found", content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<ApiResponse<ProductResponse>> deleteImage(@PathVariable @Parameter(description = "Product UUID.") UUID id,
            @org.springframework.web.bind.annotation.RequestParam(required = false) @Parameter(description = "Issue #166: version from the last read (query or form field); stale -> 409 STALE_VERSION. Omitted: no check.") Long version) {
        return success("Product image removed", products.removeImage(id, version));
    }

    private ResponseEntity<ApiResponse<ProductResponse>> success(String message, ProductResponse product) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success(message, product));
    }
}
