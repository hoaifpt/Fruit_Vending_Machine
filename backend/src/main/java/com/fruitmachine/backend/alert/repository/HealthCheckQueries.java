package com.fruitmachine.backend.alert.repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Aggregate reads of the health check: one statement per machine for the slots, one for the environment (no N+1). */
@Repository
@RequiredArgsConstructor
public class HealthCheckQueries {
    /** FVM operation 4: one health-check run at a time, also across instances. */
    private static final int FVM = 0x46564D, HEALTH_CHECK = 4;
    private final JdbcTemplate jdbc;

    /**
     * Per slot of the machine: sellable bowls (the kiosk catalog rule: the slot's head is an AVAILABLE bowl of an ACTIVE product that
     * outlives {@code holdDeadline}, in an ACTIVE slot; count of AVAILABLE unexpired bowls of that product in the slot), physical bowls
     * expiring within the window, physical bowls already expired, and the configured low-stock thresholds (ThresholdResolver). Physical = AVAILABLE, RESERVED, EXPIRED, DISPENSE_FAILED.
     */
    public record SlotCondition(UUID slotId, String slotCode, String slotStatus, long sellable, long expiring, long expired,
            Integer slotThreshold, Integer machineThreshold, Integer systemThreshold) { }

    public List<SlotCondition> slots(UUID machineId, Instant now, Instant holdDeadline, Instant expiringBy) {
        // Issue #162 (RUN-9): the low-stock count is every bowl still to be sold, whatever the head state.
        return jdbc.query(withStockLeft(slotSql("s.machine_id = ?")),
                (rs, row) -> new SlotCondition(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getLong(5), rs.getLong(6),
                        rs.getObject(7, Integer.class), rs.getObject(8, Integer.class), rs.getObject(9, Integer.class)),
                machineId, ts(holdDeadline), ts(holdDeadline), ts(now), ts(expiringBy), ts(now), machineId);
    }

    /** Issue #76: the same slot conditions for every machine that is not INACTIVE, in one statement (dashboard), plus the head bowl status. */
    public record MachineSlotCondition(UUID machineId, UUID slotId, String slotStatus, String headStatus, long sellable, long expiring, long expired,
            Integer slotThreshold, Integer machineThreshold, Integer systemThreshold) { }

    public List<MachineSlotCondition> slotsOfOperatingMachines(Instant now, Instant holdDeadline, Instant expiringBy) {
        return jdbc.query(slotSql("s.machine_id IN (SELECT id FROM machines WHERE status <> 'INACTIVE')")
                        .replace("SELECT s.id, s.slot_code, s.status,", "SELECT s.id, s.slot_code, s.status, s.machine_id, (SELECT h.status FROM heads h WHERE h.slot_id = s.id),")
                        .replace("ORDER BY s.slot_code", "ORDER BY s.machine_id, s.slot_code"),
                (rs, row) -> new MachineSlotCondition(rs.getObject(4, UUID.class), rs.getObject(1, UUID.class), rs.getString(3), rs.getString(5),
                        rs.getLong(6), rs.getLong(7), rs.getLong(8), rs.getObject(9, Integer.class), rs.getObject(10, Integer.class), rs.getObject(11, Integer.class)),
                ts(holdDeadline), ts(holdDeadline), ts(now), ts(expiringBy), ts(now));
    }

    /** The kiosk catalog rule (sellable behind a sellable head), the dashboard's count: replaced for the low-stock check. */
    private static final java.util.regex.Pattern HEAD_SELLABLE = java.util.regex.Pattern.compile(
            "\\(SELECT count\\(\\*\\) FROM phys x JOIN heads h.*?\\) AS sellable,", java.util.regex.Pattern.DOTALL);
    /**
     * Issue #162 (RUN-9): bowls of the column that can still be sold: AVAILABLE or RESERVED (reserved, not sold yet), of an ACTIVE product, not
     * expired within the hold, not sale-blocked. A jam, open gates or maintenance do not lower it (they have their own alerts); a reservation
     * does not either: the count drops when a bowl is sold, removed or expires. Same two parameters as the head rule.
     */
    private static final String STOCK_LEFT = "(SELECT count(*) FROM phys x JOIN products p ON p.id = x.product_id"
            + " WHERE x.slot_id = s.id AND s.status = 'ACTIVE' AND p.status = 'ACTIVE' AND x.status IN ('AVAILABLE', 'RESERVED')"
            + " AND x.expires_at > ? AND x.expires_at > ? AND NOT x.sale_blocked) AS sellable,";

    /** Issue #162: the slot statement with the low-stock count instead of the head rule. */
    private static String withStockLeft(String sql) {
        var matcher = HEAD_SELLABLE.matcher(sql);
        if (!matcher.find()) throw new IllegalStateException("sellable column not found");
        return matcher.replaceFirst(java.util.regex.Matcher.quoteReplacement(STOCK_LEFT));
    }

    /** One text for both: {@code machines} selects the machines (with or without a parameter). */
    private static String slotSql(String machines) {
        return """
                WITH phys AS (
                    SELECT i.id, i.slot_id, i.status, i.loaded_at, b.expires_at, b.product_id, b.sale_blocked
                    FROM inventory_items i JOIN product_batches b ON b.id = i.batch_id JOIN machine_slots s ON s.id = i.slot_id
                    WHERE %s AND i.status IN ('AVAILABLE', 'RESERVED', 'EXPIRED', 'DISPENSE_FAILED')
                ), heads AS (
                    SELECT DISTINCT ON (slot_id) slot_id, status, expires_at, product_id, sale_blocked FROM phys ORDER BY slot_id, loaded_at, id
                )
                SELECT s.id, s.slot_code, s.status,
                       (SELECT count(*) FROM phys x JOIN heads h ON h.slot_id = x.slot_id JOIN products p ON p.id = h.product_id
                        WHERE x.slot_id = s.id AND s.status = 'ACTIVE' AND h.status = 'AVAILABLE' AND h.expires_at > ? AND p.status = 'ACTIVE'
                          AND x.status = 'AVAILABLE' AND x.product_id = h.product_id AND x.expires_at > ? AND NOT h.sale_blocked AND NOT x.sale_blocked) AS sellable,
                       (SELECT count(*) FROM phys x WHERE x.slot_id = s.id AND x.status <> 'EXPIRED' AND x.expires_at > ? AND x.expires_at <= ?) AS expiring,
                       (SELECT count(*) FROM phys x WHERE x.slot_id = s.id AND (x.status = 'EXPIRED' OR x.expires_at <= ?)) AS expired,
                       s.low_stock_threshold, (SELECT m.low_stock_threshold FROM machines m WHERE m.id = s.machine_id) AS machine_threshold,
                       (SELECT default_low_stock_threshold FROM inventory_settings) AS system_threshold
                FROM machine_slots s WHERE %s ORDER BY s.slot_code""".formatted(machines, machines);
    }

    /**
     * Latest temperature and, for each direction, the start of the current run of out-of-range readings (null when the latest reading
     * is in range).
     */
    public record Environment(Instant temperatureAt, BigDecimal temperature, Instant highSince, Instant lowSince) { }

    public Environment environment(UUID machineId, BigDecimal minTemperature, BigDecimal maxTemperature) {
        return jdbc.queryForObject("""
                WITH t AS (SELECT recorded_at, temperature FROM sensor_readings WHERE machine_id = ?)
                SELECT (SELECT max(recorded_at) FROM t),
                       (SELECT temperature FROM t ORDER BY recorded_at DESC LIMIT 1),
                       (SELECT min(recorded_at) FROM t WHERE recorded_at > coalesce((SELECT max(recorded_at) FROM t WHERE temperature <= ?), '-infinity')),
                       (SELECT min(recorded_at) FROM t WHERE recorded_at > coalesce((SELECT max(recorded_at) FROM t WHERE temperature >= ?), '-infinity'))""",
                (rs, row) -> new Environment(instant(rs.getTimestamp(1)), rs.getBigDecimal(2), instant(rs.getTimestamp(3)), instant(rs.getTimestamp(4))),
                machineId, maxTemperature, minTemperature);
    }

    public List<UUID> machinesToCheck() {
        return jdbc.queryForList("SELECT id FROM machines WHERE status IN ('ACTIVE', 'MAINTENANCE') ORDER BY code", UUID.class);
    }

    /** @return false when another run holds the lock; released when the caller's transaction ends */
    public boolean tryLockRun() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Health check lock requires a transaction");
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(?, ?)", Boolean.class, FVM, HEALTH_CHECK));
    }

    private static Timestamp ts(Instant instant) {
        return Timestamp.from(instant);
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
