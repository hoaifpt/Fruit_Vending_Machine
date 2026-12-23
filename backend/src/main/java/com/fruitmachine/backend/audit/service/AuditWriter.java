package com.fruitmachine.backend.audit.service;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.context.ApplicationEventPublisher;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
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

/**
 * Issue #137: the one writer of audit_logs. A row is saved in the caller's transaction (it rolls back with the change it records), or in one of
 * its own when the caller has none (issue #189: its realtime message is sent after a commit only). The actor
 * is the authenticated user, or nobody (the system); the address is the current request's client (trusted proxies resolved), when there is one. Snapshots stay small: ids,
 * codes, names, statuses, numbers and dates; never secrets, signed URLs, bank details or photo content; text is cut to {@link #MAX_TEXT}.
 */
@Component
@Transactional
@RequiredArgsConstructor
public class AuditWriter {
    public static final int MAX_TEXT = 200;

    private final AuditLogRepository audits;
    private final UserRepository users;
    private final com.fruitmachine.backend.customerreport.ratelimit.ClientIpResolver clientIps;
    private final ApplicationEventPublisher events;

    /** The authenticated user (nobody without one) and the request's address. */
    public void write(String action, String entityType, UUID entityId, JsonNode before, JsonNode after) {
        UUID actor = currentUserId();
        writeAs(actor == null ? null : users.getReferenceById(actor), action, entityType, entityId, before, after, true);
    }

    /** A change made by the system: no user and no address, even inside a request. */
    public void writeSystem(String action, String entityType, UUID entityId, JsonNode before, JsonNode after) {
        writeAs(null, action, entityType, entityId, before, after, false);
    }

    /** @param withAddress store the current request's address (none outside a request) */
    public void writeAs(User actor, String action, String entityType, UUID entityId, JsonNode before, JsonNode after, boolean withAddress) {
        var row = new AuditLog();
        row.setUser(actor);
        row.setAction(action);
        row.setEntityType(entityType);
        row.setEntityId(entityId);
        row.setOldValue(before);
        row.setNewValue(after);
        row.setIpAddress(withAddress ? clientIp() : null);
        audits.save(row);
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.AUDIT_LOG, null, null));
    }

    /** The authenticated user's id; null without one (scheduler, machine messages). */
    public static UUID currentUserId() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof AuthenticatedUser user ? user.getId() : null;
    }

    /**
     * The client of the current request, at most 45 characters; null outside a request. Behind Caddy the remote address is the proxy's: the
     * client comes from X-Forwarded-For, honoured only from trusted proxies (REPORT_TRUSTED_PROXIES), as for the public report form.
     */
    @Transactional(propagation = Propagation.SUPPORTS)
    public String clientIp() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) return null;
        String address = clientIps.resolve(attributes.getRequest());
        if (address == null || address.isBlank()) return null;
        return address.length() > 45 ? address.substring(0, 45) : address;
    }

    /** Text for a snapshot: at most {@link #MAX_TEXT} characters. */
    public static String text(String value) {
        return value == null || value.length() <= MAX_TEXT ? value : value.substring(0, MAX_TEXT - 1) + "…";
    }
}
