package com.fruitmachine.backend.workorder.evidence.repository;

import com.fruitmachine.backend.workorder.evidence.dto.WorkLogResponse.WorkLogCommand;
import com.fruitmachine.backend.workorder.evidence.dto.WorkLogResponse.WorkLogStock;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Issue #109: commands and stock movements made under a work order. */
@Repository
@RequiredArgsConstructor
public class WorkLogQueries {
    private final JdbcTemplate jdbc;

    public List<WorkLogCommand> commands(UUID workOrderId) {
        return jdbc.query("""
                SELECT s.slot_code, c.operation, c.status, c.created_at, c.finished_at, c.failure_reason,
                       c.removed_count, c.bowl_count, c.count_mismatch
                FROM maintenance_commands c LEFT JOIN machine_slots s ON s.id = c.slot_id
                WHERE c.work_order_id = ? ORDER BY c.created_at, c.id""",
                (rs, row) -> {
                    Timestamp finished = rs.getTimestamp(5);
                    return new WorkLogCommand(rs.getString(1), rs.getString(2), rs.getString(3), rs.getTimestamp(4).toInstant(),
                            finished == null ? null : finished.toInstant(), rs.getString(6),
                            rs.getObject(7, Integer.class), rs.getObject(8, Integer.class), rs.getBoolean(9));
                }, workOrderId);
    }

    /**
     * Loads refer to a restock line; removals and hand-overs (issue #116) to the command, the task or (before tasks existed) the work order itself. The sensor count
     * is what the machine reported for this work order's commands.
     */
    public List<WorkLogStock> stock(UUID workOrderId) {
        return jdbc.query("""
                WITH moved AS (
                    SELECT t.slot_id, count(*) FILTER (WHERE t.type = 'LOAD') AS loaded, count(*) FILTER (WHERE t.type = 'REMOVE') AS removed,
                           count(*) FILTER (WHERE t.type = 'SALE') AS handed_over
                    FROM inventory_transactions t
                    WHERE (t.type IN ('LOAD', 'REMOVE') OR (t.type = 'SALE' AND t.reason = 'HANDED_OVER')) AND t.slot_id IS NOT NULL AND t.reference_id IN (
                        SELECT CAST(? AS uuid)
                        UNION ALL SELECT id FROM restock_lines WHERE work_order_id = ?
                        UNION ALL SELECT id FROM work_order_tasks WHERE work_order_id = ?
                        UNION ALL SELECT id FROM maintenance_commands WHERE work_order_id = ?)
                    GROUP BY t.slot_id
                ), counted AS (
                    SELECT slot_id, sum(bowl_count) AS bowls FROM maintenance_commands
                    WHERE work_order_id = ? AND bowl_count IS NOT NULL AND slot_id IS NOT NULL GROUP BY slot_id
                )
                SELECT s.slot_code, coalesce(m.loaded, 0), coalesce(m.removed, 0), coalesce(m.handed_over, 0), c.bowls
                FROM machine_slots s LEFT JOIN moved m ON m.slot_id = s.id LEFT JOIN counted c ON c.slot_id = s.id
                WHERE m.slot_id IS NOT NULL OR c.slot_id IS NOT NULL ORDER BY s.slot_code""",
                (rs, row) -> {
                    long handedOver = rs.getLong(4), counted = rs.getLong(5);
                    boolean notCounted = rs.wasNull();
                    return new WorkLogStock(rs.getString(1), rs.getLong(2), rs.getLong(3), handedOver, notCounted ? null : counted);
                }, workOrderId, workOrderId, workOrderId, workOrderId, workOrderId);
    }
}
