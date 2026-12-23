package com.fruitmachine.backend.auth.service;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fruitmachine.backend.audit.service.AuditActions;
import com.fruitmachine.backend.audit.service.AuditWriter;
import com.fruitmachine.backend.auth.repository.RefreshTokenRepository;
import com.fruitmachine.backend.user.repository.UserRepository;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Issue #155: session events in the audit log (entity = the user). Never a token, a token hash or a password. Refresh calls themselves are
 * not audited.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SessionAudit {
    public static final String WRONG_PASSWORD = "WRONG_PASSWORD", DISABLED = "DISABLED", LOCKED = "LOCKED";
    /** Issue #160: the failure that reached the login limit. */
    public static final String TOO_MANY_ATTEMPTS = "TOO_MANY_ATTEMPTS";

    private final AuditWriter audit;
    private final UserRepository users;
    private final RefreshTokenRepository tokens;

    /** A successful login; the user is the actor. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void loggedIn(UUID userId, UUID familyId) {
        ObjectNode after = JsonNodeFactory.instance.objectNode().put("familyId", familyId.toString());
        String agent = userAgent();
        if (agent != null) after.put("userAgent", AuditWriter.text(agent));
        audit.writeAs(users.getReferenceById(userId), AuditActions.LOGIN, AuditActions.USER, userId, null, after, true);
    }

    /**
     * A failed login, in its own transaction (the login's rolls back). Only an existing account gets a row (entity_id is required, and an
     * unknown email would record arbitrary input); an unknown email is logged as a short hash.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void loginFailed(String email, String reason) {
        String normalized = email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
        var user = users.findByEmail(normalized);
        if (user.isEmpty()) {
            log.warn("Login failed for an unknown email (sha256 prefix {})", RefreshTokenService.hash(normalized).substring(0, 12));
            return;
        }
        audit.writeAs(null, AuditActions.LOGIN_FAILED, AuditActions.USER, user.get().getId(), null,
                JsonNodeFactory.instance.objectNode().put("reason", reason), true);
    }

    /** The user ended a session. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void loggedOut(UUID userId, UUID familyId) {
        audit.writeAs(users.getReferenceById(userId), AuditActions.LOGOUT, AuditActions.USER, userId, null,
                JsonNodeFactory.instance.objectNode().put("familyId", familyId.toString()), true);
    }

    /** The backend ended a session (reuse, account unavailable). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void revoked(UUID userId, UUID familyId, String reason) {
        audit.writeAs(null, AuditActions.SESSION_REVOKED, AuditActions.USER, userId, null,
                JsonNodeFactory.instance.objectNode().put("familyId", familyId.toString()).put("reason", reason), true);
    }

    /** Every open session of the user ends (password changed or reset): one row per session, written before the revocation. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void revokingAll(UUID userId, String reason) {
        endedByUser(userId, tokens.openFamilies(userId), reason);
    }

    /** Sessions the user's own action ends: one row per session, the user is the actor. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void endedByUser(UUID userId, java.util.Collection<UUID> families, String reason) {
        for (UUID family : families) {
            audit.writeAs(users.getReferenceById(userId), AuditActions.SESSION_REVOKED, AuditActions.USER, userId, null,
                    JsonNodeFactory.instance.objectNode().put("familyId", family.toString()).put("reason", reason), true);
        }
    }

    private static String userAgent() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) return null;
        String agent = attributes.getRequest().getHeader("User-Agent");
        return agent == null || agent.isBlank() ? null : agent;
    }
}
