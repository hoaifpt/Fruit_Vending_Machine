package com.fruitmachine.backend.customerreport.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

public record ReportPhotoResponse(UUID id, String contentType, int sizeBytes,
        @Schema(description = "Issue #80: signed read-only URL of the 400 px thumbnail, valid for a few minutes (fetch the report again for a new one); "
                + "null for photos not yet moved to blob storage.", types = {"string", "null"}) String thumbnailUrl,
        @Schema(description = "Signed read-only URL of the full photo, valid for a few minutes (fetch the report again for a new one); use it "
                + "directly in <img src> (no CORS needed). null for photos not yet moved to blob storage: then GET .../photos/{photoId} "
                + "(streamed by the backend).", types = {"string", "null"}) String url) {
}
