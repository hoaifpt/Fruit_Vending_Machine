package com.fruitmachine.backend.product.mapper;

import com.fruitmachine.backend.media.service.MediaService;
import com.fruitmachine.backend.product.dto.ProductResponse;
import com.fruitmachine.backend.product.entity.Product;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ProductMapper {
    private final MediaService media;

    public ProductResponse toResponse(Product product) {
        // Issue #80: the uploaded image wins over the legacy URL text.
        String uploaded = media.publicUrl(product.getImageMedia());
        return new ProductResponse(product.getId(), product.getSku(), product.getName(), product.getDescription(),
                product.getPrice(), uploaded != null ? uploaded : product.getImageUrl(), media.thumbnailUrl(product.getImageMedia()),
                product.getStatus(), product.getCreatedAt(), product.getUpdatedAt(), com.fruitmachine.backend.common.error.Versions.of(product.getVersion()));
    }
}
