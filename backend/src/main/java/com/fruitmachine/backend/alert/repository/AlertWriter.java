package com.fruitmachine.backend.alert.repository;

import com.fruitmachine.backend.alert.service.AlertSpec;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** System writes of alerts: de-duplicated insert and auto-resolve, each one conditional statement on uq_alerts_open_dedupe. */
@Repository
@RequiredArgsConstructor
public class AlertWriter {
    public static final String CONDITION_CLEARED = "Condition cleared";
    private final JdbcTemplate jdbc;

    /** @return the new alert id, or empty when an unresolved alert with the same key already exists */
    public Optional<UUID> insertIfAbsent(AlertSpec spec, Instant now) {
        Timestamp at = Timestamp.from(now);
        List<UUID> ids = jdbc.query("""
                INSERT INTO alerts (machine_id, slot_id, type, severity, title, message, status, triggered_at, error_code, dedupe_key,
                                    created_at, updated_at, details)
                VALUES (?, ?, ?, ?, ?, ?, 'OPEN', ?, ?, ?, ?, ?, ?::jsonb)
                ON CONFLICT (dedupe_key) WHERE status <> 'RESOLVED' DO NOTHING
                RETURNING id""", (rs, row) -> rs.getObject(1, UUID.class),
                spec.machineId(), spec.slotId(), spec.type().name(), spec.severity().name(), spec.title(), spec.message(), at,
                spec.errorCode(), spec.dedupeKey(), at, at, json(spec));
        return ids.stream().findFirst();
    }

    /** An alert row that was really changed. */
    public record Changed(UUID id, UUID machineId) { }

    /** Issue #110: the unresolved alert keeps describing the present state (text and details); unchanged values write nothing. */
    public Optional<Changed> refresh(AlertSpec spec, Instant now) {
        return changed("""
                UPDATE alerts SET message = ?, details = ?::jsonb, updated_at = GREATEST(?, created_at)
                WHERE dedupe_key = ? AND status <> 'RESOLVED' AND (message IS DISTINCT FROM ? OR details IS DISTINCT FROM ?::jsonb)
                RETURNING id, machine_id""",
                spec.message(), json(spec), Timestamp.from(now), spec.dedupeKey(), spec.message(), json(spec));
    }

    private static String json(AlertSpec spec) {
        return spec.details() == null ? null : spec.details().toString();
    }

    /** OPEN/ACKNOWLEDGED -> RESOLVED by the system (resolved_by NULL). @return the alert that was resolved, if any */
    public Optional<Changed> resolveBySystem(String dedupeKey, Instant now) {
        Timestamp at = Timestamp.from(now);
        return changed("""
                UPDATE alerts SET status = 'RESOLVED', resolved_at = GREATEST(?, triggered_at), resolved_by = NULL,
                       resolution_note = ?, updated_at = GREATEST(?, created_at)
                WHERE dedupe_key = ? AND status <> 'RESOLVED'
                RETURNING id, machine_id""", at, CONDITION_CLEARED, at, dedupeKey);
    }

    private Optional<Changed> changed(String sql, Object... args) {
        return jdbc.query(sql, (rs, row) -> new Changed(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)), args).stream().findFirst();
    }

    public boolean isUnresolved(String dedupeKey) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM alerts WHERE dedupe_key = ? AND status <> 'RESOLVED')",
                Boolean.class, dedupeKey));
    }
}
