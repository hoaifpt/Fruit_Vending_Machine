package com.fruitmachine.backend.machine.service;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fruitmachine.backend.audit.service.AuditActions;
import com.fruitmachine.backend.audit.service.AuditWriter;
import com.fruitmachine.backend.machine.enums.SlotColumn;
import com.fruitmachine.backend.machine.enums.SlotStatus;
import com.fruitmachine.backend.machine.event.MachineOfflineReportedEvent;
import com.fruitmachine.backend.machine.event.MachineRebootDetectedEvent;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Presence and diagnostics of a machine, written with one conditional UPDATE per message: forward-only (an older message never
 * moves last_seen_at back), no entity load, and machines.updated_at untouched (it tracks configuration edits). The UPDATE locks
 * only the machine row for the rest of the short transaction, so it serializes with configuration updates of that row without
 * deadlocks or lost updates: the two write disjoint columns (Machine maps presence columns as not updatable).
 * The previous values come back through PostgreSQL 18 {@code RETURNING old.*} for reboot detection and the recovery log.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MachinePresenceService {
    /** Diagnostics of a valid heartbeat (contract §5.2); wifiRssi and freeHeap may be null, never defaulted to 0. columnCount null = not reported. */
    public record Heartbeat(long uptimeSeconds, String firmwareVersion, Short wifiRssi, Long freeHeapBytes, Integer columnCount) { }

    private record Previous(Instant lastSeenAt, Instant lastOfflineAt, Long uptimeSeconds, boolean firmwareChanged,
            Integer oldColumns, Integer newColumns) { }

    private static final String RETURNING = """
             WHERE id = ? AND (last_seen_at IS NULL OR last_seen_at <= ?)
            RETURNING old.last_seen_at, old.last_offline_at, old.uptime_seconds,
                      old.firmware_version IS DISTINCT FROM new.firmware_version, old.column_count, new.column_count""";
    // Slots in id order, as everywhere: the machine row is locked already.
    private static final String DEACTIVATE = """
            WITH beyond AS (SELECT id FROM machine_slots WHERE machine_id = ? AND status = 'ACTIVE' AND NOT (slot_code = ANY (?)) ORDER BY id FOR UPDATE)
            UPDATE machine_slots s SET status = 'INACTIVE', updated_at = GREATEST(s.updated_at, ?) FROM beyond WHERE s.id = beyond.id RETURNING s.slot_code""";

    private final JdbcTemplate jdbc;
    private final ConnectivityEvaluator connectivity;
    private final ApplicationEventPublisher events;
    private final AuditWriter audit;

    /** Any valid message other than status OFFLINE: the machine was heard from. */
    @Transactional
    public void touch(UUID machineId, String machineCode, Instant now) {
        after(machineId, machineCode, now, null, update("UPDATE machines SET last_seen_at = ?" + RETURNING, ts(now), machineId, ts(now)));
    }

    /** Valid heartbeat: last_seen_at, last_heartbeat_at and every diagnostic field in one statement; absent optionals become NULL. */
    @Transactional
    public void heartbeat(UUID machineId, String machineCode, Heartbeat beat, Instant now) {
        after(machineId, machineCode, now, beat.uptimeSeconds(), update("""
                UPDATE machines SET last_seen_at = ?, last_heartbeat_at = ?, firmware_version = ?, uptime_seconds = ?,
                       wifi_rssi = ?, free_heap_bytes = ?, column_count = COALESCE(CAST(? AS INTEGER), column_count)""" + RETURNING,
                ts(now), ts(now), beat.firmwareVersion(), beat.uptimeSeconds(), beat.wifiRssi(), beat.freeHeapBytes(), beat.columnCount(), machineId, ts(now)));
    }

    /** status ONLINE: presence plus the diagnostics it carries; a field the message omits keeps its stored value. */
    @Transactional
    public void online(UUID machineId, String machineCode, String firmwareVersion, Long uptimeSeconds, Integer columnCount, Instant now) {
        after(machineId, machineCode, now, uptimeSeconds, update("""
                UPDATE machines SET last_seen_at = ?, firmware_version = COALESCE(CAST(? AS VARCHAR), firmware_version),
                       uptime_seconds = COALESCE(CAST(? AS BIGINT), uptime_seconds),
                       column_count = COALESCE(CAST(? AS INTEGER), column_count)""" + RETURNING,
                ts(now), firmwareVersion, uptimeSeconds, columnCount, machineId, ts(now)));
    }

    /** status OFFLINE (Last Will): last_offline_at only; last_seen_at is not touched, so connectivity becomes OFFLINE at once. */
    @Transactional
    public void offline(UUID machineId, String machineCode, Instant now) {
        int rows = jdbc.update("UPDATE machines SET last_offline_at = ? WHERE id = ? AND (last_offline_at IS NULL OR last_offline_at < ?)",
                ts(now), machineId, ts(now));
        if (rows == 1) {
            changed(machineId);
            events.publishEvent(new MachineOfflineReportedEvent(machineId, machineCode, now));
        }
    }

    private List<Previous> update(String sql, Object... args) {
        return jdbc.query(sql, (rs, row) -> new Previous(instant(rs.getTimestamp(1)), instant(rs.getTimestamp(2)),
                rs.getObject(3) == null ? null : rs.getLong(3), rs.getBoolean(4),
                rs.getObject(5, Integer.class), rs.getObject(6, Integer.class)), args);
    }

    private void after(UUID machineId, String machineCode, Instant now, Long newUptime, List<Previous> result) {
        if (result.isEmpty()) {
            log.debug("Presence of machine {} not updated: a newer message was already applied", machineCode);
            return;
        }
        Previous before = result.getFirst();
        boolean back = before.lastSeenAt() != null && (connectivity.silentLongerThanOfflineThreshold(before.lastSeenAt(), now)
                || (before.lastOfflineAt() != null && !before.lastOfflineAt().isBefore(before.lastSeenAt())));
        if (back) {
            log.info("Machine {} back online after {}", machineCode, Duration.between(before.lastSeenAt(), now).withNanos(0));
        }
        boolean columnsChanged = !Objects.equals(before.oldColumns(), before.newColumns());
        if (columnsChanged) columnsReported(machineId, machineCode, before.oldColumns(), before.newColumns(), now);
        // Issue #185: only what a screen shows differently; an ordinary heartbeat announces nothing.
        if (back || before.lastSeenAt() == null || before.firmwareChanged() || columnsChanged) changed(machineId);
        if (newUptime != null && before.uptimeSeconds() != null && newUptime < before.uptimeSeconds()) {
            events.publishEvent(new MachineRebootDetectedEvent(machineId, machineCode, before.uptimeSeconds(), newUptime));
        }
    }

    /** Issue #195: columns the machine can no longer run stop selling; more columns activate nothing, the Admin does. */
    private void columnsReported(UUID machineId, String machineCode, Integer before, int columns, Instant now) {
        log.info("Machine {} reports {} column(s), before: {}", machineCode, columns, before == null ? "not reported" : before);
        var codes = jdbc.query(DEACTIVATE, (rs, row) -> rs.getString(1), machineId, SlotColumn.first(columns).toArray(String[]::new), ts(now))
                .stream().sorted().toList();
        if (codes.isEmpty()) return;
        log.warn("Machine {} cannot run column(s) {} any more: set INACTIVE", machineCode, codes);
        var json = JsonNodeFactory.instance;
        var after = json.objectNode().put("supportedColumns", columns).put("status", SlotStatus.INACTIVE.name());
        codes.forEach(after.putArray("slotCodes")::add);
        audit.writeSystem(AuditActions.MACHINE_COLUMNS_DEACTIVATED_AUTO, AuditActions.MACHINE, machineId,
                json.objectNode().put("supportedColumns", before == null ? SlotColumn.DEFAULT_SUPPORTED : before).put("status", SlotStatus.ACTIVE.name()), after);
    }

    private void changed(UUID machineId) {
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.MACHINE, machineId, machineId));
    }

    private static Timestamp ts(Instant instant) {
        return Timestamp.from(instant);
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
