package com.fruitmachine.backend.media.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fruitmachine.backend.audit.entity.AuditLog;
import com.fruitmachine.backend.audit.repository.AuditLogRepository;
import com.fruitmachine.backend.media.entity.MediaFile;
import com.fruitmachine.backend.security.user.AuthenticatedUser;
import com.fruitmachine.backend.user.repository.UserRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** Issue #80: audit_logs rows of image changes (PRODUCT_IMAGE_* / MACHINE_IMAGE_*) with the current user and address. */
@Component
@RequiredArgsConstructor
public class MediaAudit {
    private final com.fruitmachine.backend.audit.service.AuditWriter writer;
    private final UserRepository users;

    public static UUID actorId() {
        return ((AuthenticatedUser) SecurityContextHolder.getContext().getAuthentication().getPrincipal()).getId();
    }

    /** Media id, blob name, type, size and dimensions; never a URL (catalog URLs are derivable, signed ones are secrets). */
    public static JsonNode describe(MediaFile media) {
        if (media == null) return null;
        return JsonNodeFactory.instance.objectNode().put("mediaId", media.getId().toString()).put("blobName", media.getBlobName())
                .put("contentType", media.getContentType()).put("sizeBytes", media.getSizeBytes()).put("width", media.getWidth())
                .put("height", media.getHeight()).put("sha256", media.getSha256());
    }

    /** Issue #137: through AuditWriter, with the current user (required) and address. */
    public void write(String action, String entityType, UUID entityId, JsonNode before, JsonNode after) {
        writer.writeAs(users.getReferenceById(actorId()), action, entityType, entityId, before, after, true);
    }
}
