package com.fruitmachine.backend.customerreport.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.audit.entity.AuditLog;
import com.fruitmachine.backend.audit.repository.AuditLogRepository;
import com.fruitmachine.backend.security.user.AuthenticatedUser;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.user.repository.UserRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** audit_logs rows of customer report changes, with the current user and address. Contact data is never written here. */
@Component
@RequiredArgsConstructor
public class ReportAudit {
    private final com.fruitmachine.backend.audit.service.AuditWriter writer;
    private final UserRepository users;

    public User actor() {
        return users.getReferenceById(actorId());
    }

    public static UUID actorId() {
        return ((AuthenticatedUser) SecurityContextHolder.getContext().getAuthentication().getPrincipal()).getId();
    }

    public void write(String action, String entityType, UUID entityId, JsonNode before, JsonNode after) {
        write(actor(), action, entityType, entityId, before, after);
    }

    /** Issue #137: through AuditWriter. */
    public void write(User actor, String action, String entityType, UUID entityId, JsonNode before, JsonNode after) {
        writer.writeAs(actor, action, entityType, entityId, before, after, true);
    }

    /** A change made by an anonymous submission: no user and no address (only its hash is ever stored, in the report). */
    public void writePublic(String action, String entityType, UUID entityId, JsonNode after) {
        writer.writeAs(null, action, entityType, entityId, null, after, false);
    }
}
