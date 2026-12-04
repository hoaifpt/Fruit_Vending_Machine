package com.fruitmachine.backend.workorder.evidence.repository;

import com.fruitmachine.backend.workorder.evidence.dto.WorkOrderReviewResponse.MachineEventActivity;
import com.fruitmachine.backend.workorder.evidence.dto.WorkOrderReviewResponse.MaintenanceCommandActivity;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Issue #82 §6: what a machine did between two instants (maintenance commands incl. refill gate, machine events), for the reviewer. */
@Repository
@RequiredArgsConstructor
public class MachineActivityQueries {
    public static final int LIMIT = 200;
    private final JdbcTemplate jdbc;

    public List<MaintenanceCommandActivity> maintenanceCommands(UUID machineId, Instant from, Instant to) {
        return jdbc.query("""
                SELECT c.id, c.command_code, c.operation, c.status, s.slot_code, c.reason, c.removed_count, c.created_at, c.finished_at
                FROM maintenance_commands c LEFT JOIN machine_slots s ON s.id = c.slot_id
                WHERE c.machine_id = ? AND c.created_at >= ? AND c.created_at <= ? ORDER BY c.created_at, c.id LIMIT ?""",
                (rs, row) -> new MaintenanceCommandActivity(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), (Integer) rs.getObject(7), rs.getTimestamp(8).toInstant(),
                        rs.getTimestamp(9) == null ? null : rs.getTimestamp(9).toInstant()),
                machineId, Timestamp.from(from), Timestamp.from(to), LIMIT);
    }

    public List<MachineEventActivity> machineEvents(UUID machineId, Instant from, Instant to) {
        return jdbc.query("""
                SELECT event_type, created_at FROM machine_events
                WHERE machine_id = ? AND created_at >= ? AND created_at <= ? ORDER BY created_at, id LIMIT ?""",
                (rs, row) -> new MachineEventActivity(rs.getString(1), rs.getTimestamp(2).toInstant()),
                machineId, Timestamp.from(from), Timestamp.from(to), LIMIT);
    }
}
