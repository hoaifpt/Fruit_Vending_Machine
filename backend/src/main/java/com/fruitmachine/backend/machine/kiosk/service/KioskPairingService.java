package com.fruitmachine.backend.machine.kiosk.service;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fruitmachine.backend.audit.entity.AuditLog;
import com.fruitmachine.backend.audit.repository.AuditLogRepository;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.machine.entity.Machine;
import com.fruitmachine.backend.machine.enums.MachineStatus;
import com.fruitmachine.backend.machine.kiosk.config.KioskProperties;
import com.fruitmachine.backend.machine.kiosk.dto.KioskPairingRequest;
import com.fruitmachine.backend.machine.kiosk.dto.KioskPairingResponse;
import com.fruitmachine.backend.machine.kiosk.dto.PairingCodeCreatedResponse;
import com.fruitmachine.backend.machine.kiosk.dto.PairingCodeResponse;
import com.fruitmachine.backend.machine.kiosk.entity.KioskPairingCode;
import com.fruitmachine.backend.machine.kiosk.repository.KioskPairingCodeRepository;
import com.fruitmachine.backend.machine.repository.MachineRepository;
import com.fruitmachine.backend.payment.gateway.HmacSha256;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.security.user.AuthenticatedUser;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Issue #78: one-time pairing codes. An administrator creates a short code for a machine (shown once, only its HMAC stored); the kiosk
 * exchanges it through the public endpoint for the machine's key, which revokes the previous key. Codes and keys are never logged or
 * audited. Lock order: Machine, then the code row (creation and pairing alike).
 */
@Slf4j
@Service
public class KioskPairingService {
    public static final String INVALID = "INVALID_PAIRING_CODE";
    public static final String CLOSED = "PAIRING_CODE_CLOSED";
    public static final String MACHINE_INACTIVE = "MACHINE_INACTIVE";
    public static final String AUDIT_CREATED = "KIOSK_PAIRING_CODE_CREATED";
    public static final String AUDIT_CANCELLED = "KIOSK_PAIRING_CODE_CANCELLED";
    public static final String AUDIT_PAIRED = "KIOSK_PAIRED";
    /** Global failed-attempt counter key of the rate limiter (shared with KioskPairingRateLimitInterceptor). */
    public static final String FAILED_KEY = "kiosk-pairing-failed";
    static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final int CODE_LENGTH = 8;
    private static final int LABEL_MAX = 64;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final KioskPairingCodeRepository codes;
    private final MachineRepository machines;
    private final UserRepository users;
    private final KioskCredentialService credentials;
    private final AuditLogRepository audits;
    private final SlidingWindowRateLimiter limiter;
    private final EntityManager entityManager;
    private final KioskProperties properties;
    private final Clock clock;
    private final String secret;
    private final AtomicInteger failuresSinceLog = new AtomicInteger();
    private volatile Instant lastFailureLog = Instant.EPOCH;

    public KioskPairingService(KioskPairingCodeRepository codes, MachineRepository machines, UserRepository users, KioskCredentialService credentials,
            AuditLogRepository audits, SlidingWindowRateLimiter limiter, EntityManager entityManager, KioskProperties properties, Clock clock) {
        this.codes = codes;
        this.machines = machines;
        this.users = users;
        this.credentials = credentials;
        this.audits = audits;
        this.limiter = limiter;
        this.entityManager = entityManager;
        this.properties = properties;
        this.clock = clock;
        if (properties.pairing().secret().isBlank()) {
            byte[] random = new byte[32];
            RANDOM.nextBytes(random);
            this.secret = Base64.getEncoder().encodeToString(random);
            log.warn("KIOSK_PAIRING_SECRET is not set: pairing codes use a per-start random secret and do not survive a restart");
        } else {
            this.secret = properties.pairing().secret();
        }
    }

    // ---- administrator ----

    @Transactional
    @PreAuthorize(Permissions.HAS_KIOSK_PAIRING_MANAGE)
    public PairingCodeCreatedResponse create(UUID machineId) {
        Machine machine = machines.findForUpdateById(machineId).orElseThrow(KioskPairingService::missingMachine);
        if (machine.getStatus() == MachineStatus.INACTIVE) throw new ConflictException(MACHINE_INACTIVE + ": the machine is INACTIVE");
        Instant now = now();
        User actor = actor();
        codes.findOpenForUpdateByMachineId(machineId).ifPresent(open -> {
            // An expired open code is closed by the system at its expiry; a usable one is cancelled by the new code's creator.
            boolean expired = !open.getExpiresAt().isAfter(now);
            open.setCancelledAt(expired ? open.getExpiresAt() : now);
            open.setCancelledBy(expired ? null : actor);
            codes.saveAndFlush(open);
        });
        String code = newCode();
        var row = new KioskPairingCode();
        row.setMachineId(machineId);
        row.setCodeHash(hash(code));
        row.setExpiresAt(now.plus(properties.pairing().ttl()));
        row.setCreatedBy(actor);
        codes.saveAndFlush(row);
        audit(actor, AUDIT_CREATED, machineId, JsonNodeFactory.instance.objectNode().put("machineCode", machine.getCode())
                .put("pairingCodeId", row.getId().toString()).put("expiresAt", row.getExpiresAt().toString()));
        return new PairingCodeCreatedResponse(row.getId(), code.substring(0, 4) + "-" + code.substring(4), row.getExpiresAt(), machineId, machine.getCode());
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_KIOSK_PAIRING_MANAGE)
    public List<PairingCodeResponse> list(UUID machineId) {
        if (!machines.existsById(machineId)) throw missingMachine();
        Instant now = clock.instant();
        return codes.findHistoryByMachineId(machineId).stream().map(c -> response(c, now)).toList();
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_KIOSK_PAIRING_MANAGE)
    public PairingCodeResponse cancel(UUID machineId, UUID codeId) {
        machines.findForUpdateById(machineId).orElseThrow(KioskPairingService::missingMachine);
        KioskPairingCode code = codes.findForUpdateByIdAndMachineId(codeId, machineId)
                .orElseThrow(() -> new ResourceNotFoundException("Pairing code not found"));
        if (!code.open()) throw new ConflictException(CLOSED + ": the pairing code was already used or cancelled");
        User actor = actor();
        code.setCancelledAt(now());
        code.setCancelledBy(actor);
        codes.saveAndFlush(code);
        audit(actor, AUDIT_CANCELLED, machineId, JsonNodeFactory.instance.objectNode().put("pairingCodeId", code.getId().toString())
                .put("expiresAt", code.getExpiresAt().toString()));
        return response(code, clock.instant());
    }

    // ---- public exchange ----

    /**
     * Exchanges a code for the machine's key. Every failure (unknown, used, cancelled, expired, INACTIVE machine, malformed) is the same
     * 400 and counts against the global failed-attempt cap. The code row is locked, so a concurrent second use fails.
     */
    @Transactional
    public KioskPairingResponse pair(KioskPairingRequest request, String clientIp) {
        String normalized = normalize(request == null ? null : request.code());
        String label = label(request == null ? null : request.deviceLabel());
        if (normalized == null) throw invalid();
        String hash = hash(normalized);
        List<UUID> machine = entityManager.createQuery("select c.machineId from KioskPairingCode c where c.codeHash = :hash", UUID.class)
                .setParameter("hash", hash).getResultList();
        if (machine.isEmpty()) throw invalid();
        Machine locked = machines.findForUpdateById(machine.getFirst()).orElseThrow(this::invalid);
        KioskPairingCode code = codes.findForUpdateByCodeHash(hash).orElseThrow(this::invalid);
        Instant now = now();
        if (!code.open() || !code.getExpiresAt().isAfter(now) || locked.getStatus() == MachineStatus.INACTIVE) throw invalid();

        User creator = code.getCreatedBy();
        var issued = credentials.issueByPairing(locked.getId(), creator, label);
        code.setUsedAt(now);
        code.setUsedCredentialId(issued.credentialId());
        codes.saveAndFlush(code);
        ObjectNode details = JsonNodeFactory.instance.objectNode().put("machineCode", locked.getCode()).put("credentialId", issued.credentialId().toString())
                .put("pairingCodeId", code.getId().toString()).put("ipHash", HmacSha256.hex(secret, clientIp == null ? "" : clientIp));
        details.put("deviceLabel", label);
        // Public request: the address is kept only as its HMAC (ipHash), never raw.
        audit(null, AUDIT_PAIRED, locked.getId(), details, false);
        log.info("Kiosk of machine {} paired (credential {})", locked.getCode(), issued.credentialId());
        return new KioskPairingResponse(issued.apiKey(), issued.credentialId(),
                new KioskPairingResponse.PairedMachine(locked.getId(), locked.getCode(), locked.getName(), locked.getStatus()));
    }

    /** Uppercase, spaces and dashes removed, O -> 0, I / L -> 1; null unless 8 Crockford characters remain. */
    static String normalize(String code) {
        if (code == null) return null;
        String value = code.toUpperCase(Locale.ROOT).replace(" ", "").replace("-", "").replace('O', '0').replace('I', '1').replace('L', '1');
        if (value.length() != CODE_LENGTH) return null;
        for (char c : value.toCharArray()) if (ALPHABET.indexOf(c) < 0) return null;
        return value;
    }

    private BadRequestException invalid() {
        limiter.record(FAILED_KEY);
        int failures = failuresSinceLog.incrementAndGet();
        Instant now = clock.instant();
        if (!now.isBefore(lastFailureLog.plusSeconds(60))) {
            lastFailureLog = now;
            failuresSinceLog.set(0);
            log.warn("{} failed kiosk pairing attempt(s) in the last minute", failures);
        }
        return new BadRequestException(INVALID + ": the pairing code is invalid or expired");
    }

    private static String label(String value) {
        if (value == null) return null;
        String stripped = value.strip();
        if (stripped.isEmpty()) return null;
        if (stripped.length() > LABEL_MAX) throw new BadRequestException("deviceLabel must be at most 64 characters");
        return stripped;
    }

    private String newCode() {
        for (int attempt = 0; attempt < 5; attempt++) {
            var code = new StringBuilder(CODE_LENGTH);
            for (int i = 0; i < CODE_LENGTH; i++) code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
            String value = code.toString();
            if (entityManager.createQuery("select count(c) from KioskPairingCode c where c.codeHash = :hash", Long.class)
                    .setParameter("hash", hash(value)).getSingleResult() == 0) return value;
        }
        throw new ConflictException("Could not allocate a unique pairing code");
    }

    private String hash(String normalized) {
        return HmacSha256.hex(secret, normalized);
    }

    private static PairingCodeResponse response(KioskPairingCode c, Instant now) {
        String status = c.getUsedAt() != null ? "USED" : c.getCancelledAt() != null ? "CANCELLED" : c.getExpiresAt().isAfter(now) ? "OPEN" : "EXPIRED";
        return new PairingCodeResponse(c.getId(), status, c.getCreatedAt(), c.getExpiresAt(), c.getCreatedBy().getId(), c.getUsedAt(),
                c.getUsedCredentialId(), c.getCancelledAt(), c.getCancelledBy() == null ? null : c.getCancelledBy().getId());
    }

    private void audit(User actor, String action, UUID machineId, ObjectNode details) {
        audit(actor, action, machineId, details, true);
    }

    private void audit(User actor, String action, UUID machineId, ObjectNode details, boolean withAddress) {
        var row = new AuditLog();
        row.setUser(actor);
        row.setAction(action);
        row.setEntityType("Machine");
        row.setEntityId(machineId);
        row.setNewValue(details);
        row.setIpAddress(withAddress ? clientIp() : null);
        audits.save(row);
    }

    private User actor() {
        return users.getReferenceById(((AuthenticatedUser) SecurityContextHolder.getContext().getAuthentication().getPrincipal()).getId());
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static String clientIp() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) return null;
        String address = attributes.getRequest().getRemoteAddr();
        if (address == null || address.isBlank()) return null;
        return address.length() > 45 ? address.substring(0, 45) : address;
    }

    private static ResourceNotFoundException missingMachine() {
        return new ResourceNotFoundException("Machine not found");
    }
}
