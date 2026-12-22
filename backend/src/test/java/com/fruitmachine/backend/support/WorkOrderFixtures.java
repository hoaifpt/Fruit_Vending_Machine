package com.fruitmachine.backend.support;

import java.security.SecureRandom;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Issue #89: column operations need an IN_PROGRESS work order of the machine assigned to the caller; tests insert one directly. */
public final class WorkOrderFixtures {
    private static final String CODE_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final SecureRandom RANDOM = new SecureRandom();

    private WorkOrderFixtures() {
    }

    /**
     * A MAINTENANCE work order of the machine, IN_PROGRESS and assigned to the user, started before tasks existed (issue #93
     * legacy_column_scope): column operations need no task, as in the tests written for #64 / #89 / #91.
     */
    public static UUID inProgress(JdbcTemplate jdbc, UUID machineId, UUID assigneeId) {
        UUID id = insert(jdbc, machineId, assigneeId, "IN_PROGRESS");
        jdbc.update("UPDATE work_orders SET legacy_column_scope = TRUE WHERE id = ?", id);
        return id;
    }

    /** Issue #93: an IN_PROGRESS work order assigned to the user whose column operations are scoped by its tasks. */
    public static UUID scoped(JdbcTemplate jdbc, UUID machineId, UUID assigneeId) {
        return insert(jdbc, machineId, assigneeId, "IN_PROGRESS");
    }

    /**
     * Issue #168 (FLOW-4e): a work order without tasks (and not of a plan) gets the type that takes {@code taskType}, so tests about column work can
     * keep their scoped work order. A work order that has tasks already keeps its type.
     */
    public static void fitType(JdbcTemplate jdbc, UUID workOrderId, String taskType) {
        var type = com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType.valueOf(taskType);
        String current = jdbc.queryForObject("SELECT type FROM work_orders WHERE id = ?", String.class, workOrderId);
        if (com.fruitmachine.backend.workorder.task.service.TaskTypes.allowed(com.fruitmachine.backend.workorder.enums.WorkOrderType.valueOf(current), type)) return;
        boolean empty = jdbc.queryForObject("SELECT count(*) FROM work_order_tasks WHERE work_order_id = ?", Long.class, workOrderId) == 0;
        if (!empty) return;
        for (var candidate : com.fruitmachine.backend.workorder.enums.WorkOrderType.values())
            if (com.fruitmachine.backend.workorder.task.service.TaskTypes.allowed(candidate, type)) {
                jdbc.update("UPDATE work_orders SET type = ? WHERE id = ? AND maintenance_plan_id IS NULL", candidate.name(), workOrderId);
                return;
            }
    }

    /** Issue #93: an OPEN task of the work order on a slot. */
    public static UUID task(JdbcTemplate jdbc, UUID workOrderId, UUID slotId, String type) {
        return jdbc.queryForObject("INSERT INTO work_order_tasks (work_order_id, machine_id, slot_id, type) "
                + "SELECT ?, machine_id, id, ? FROM machine_slots WHERE id = ? RETURNING id", UUID.class, workOrderId, type, slotId);
    }

    /** Issue #104: ADMIN and STAFF may both operate columns; this moves a user to a test role that only executes work orders. */
    public static void cannotOperateColumns(JdbcTemplate jdbc, UUID userId) {
        UUID role = UUID.randomUUID();
        jdbc.update("INSERT INTO roles (id, name, description) VALUES (?, ?, 'test only')", role, "TEST_" + role.toString().substring(0, 8).toUpperCase());
        jdbc.update("INSERT INTO role_permissions (role_id, permission_id) SELECT ?, id FROM permissions WHERE code IN ('WORK_ORDER_EXECUTE', 'WORK_ORDER_READ_ASSIGNED')", role);
        jdbc.update("DELETE FROM user_roles WHERE user_id = ?", userId);
        jdbc.update("INSERT INTO user_roles (user_id, role_id) VALUES (?, ?)", userId, role);
    }

    /**
     * Issue #136: Staff reads stock and jammed orders only of machines of their ASSIGNED / ACCEPTED / IN_PROGRESS work orders. Puts the machine
     * in the user's scope with an ASSIGNED work order, unless they already have an open one there.
     */
    public static void inScope(JdbcTemplate jdbc, UUID machineId, UUID userId) {
        Long open = jdbc.queryForObject("SELECT count(*) FROM work_orders WHERE machine_id = ? AND assignee_id = ? AND status IN ('ASSIGNED', 'ACCEPTED', 'IN_PROGRESS')",
                Long.class, machineId, userId);
        if (open == null || open == 0) insert(jdbc, machineId, userId, "ASSIGNED");
    }

    /** A work order in another status (OPEN has no assignee; DONE and CANCELLED get their required fields). */
    public static UUID withStatus(JdbcTemplate jdbc, UUID machineId, UUID assigneeId, String status) {
        return insert(jdbc, machineId, assigneeId, status);
    }

    private static UUID insert(JdbcTemplate jdbc, UUID machineId, UUID assigneeId, String status) {
        UUID id = UUID.randomUUID();
        StringBuilder code = new StringBuilder("WO-20261207-");
        for (int i = 0; i < 8; i++) code.append(CODE_ALPHABET.charAt(RANDOM.nextInt(CODE_ALPHABET.length())));
        boolean started = status.equals("IN_PROGRESS") || status.equals("PENDING_REVIEW") || status.equals("DONE");
        jdbc.update("""
                INSERT INTO work_orders (id, code, type, source, machine_id, title, status, assignee_id, created_at, accepted_at, started_at,
                    submitted_at, submitted_by, result_note, completed_at, completed_by, cancelled_at, cancel_reason)
                VALUES (?, ?, 'MAINTENANCE', 'MANUAL', ?, 'Column work', ?, ?, now() - interval '1 hour',
                    CASE WHEN ? = 'ACCEPTED' THEN now() - interval '40 minutes' END,
                    CASE WHEN ? THEN now() - interval '30 minutes' END,
                    CASE WHEN ? IN ('PENDING_REVIEW', 'DONE') THEN now() - interval '10 minutes' END,
                    CASE WHEN ? IN ('PENDING_REVIEW', 'DONE') THEN ?::uuid END,
                    CASE WHEN ? IN ('PENDING_REVIEW', 'DONE') THEN 'Done on site' END,
                    CASE WHEN ? = 'DONE' THEN now() - interval '5 minutes' END,
                    CASE WHEN ? = 'DONE' THEN ?::uuid END,
                    CASE WHEN ? = 'CANCELLED' THEN now() - interval '5 minutes' END,
                    CASE WHEN ? = 'CANCELLED' THEN 'Not needed' END)""",
                id, code.toString(), machineId, status, status.equals("OPEN") ? null : assigneeId, status, started,
                status, status, assigneeId, status, status, status, assigneeId, status, status);
        return id;
    }
}
