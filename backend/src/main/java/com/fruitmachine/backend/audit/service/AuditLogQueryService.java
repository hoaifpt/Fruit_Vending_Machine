package com.fruitmachine.backend.audit.service;

import com.fruitmachine.backend.audit.dto.AuditLogPageResponse;
import com.fruitmachine.backend.audit.dto.AuditLogResponse;
import com.fruitmachine.backend.audit.entity.AuditLog;
import com.fruitmachine.backend.audit.repository.AuditLogRepository;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.common.request.TimeRange;
import com.fruitmachine.backend.security.permission.Permissions;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read-only audit log for AUDIT_LOG_READ (ADMIN), filtered and paged in the database. */
@Service
@RequiredArgsConstructor
public class AuditLogQueryService {
    public static final int MAX_PAGE_SIZE = 200;
    public static final String SYSTEM = "system";

    private final AuditLogRepository audits;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    /** Issue #162: one statement per entity type giving (id, label) for the ids of a page. */
    private static final java.util.Map<String, String> LABELS = java.util.Map.ofEntries(
            java.util.Map.entry("WorkOrder", "SELECT id, code FROM work_orders WHERE id = ANY(?)"),
            java.util.Map.entry("Machine", "SELECT id, code FROM machines WHERE id = ANY(?)"),
            java.util.Map.entry("Product", "SELECT id, sku || ' · ' || name FROM products WHERE id = ANY(?)"),
            java.util.Map.entry("ProductBatch", "SELECT id, batch_code FROM product_batches WHERE id = ANY(?)"),
            java.util.Map.entry("CustomerReport", "SELECT id, code FROM customer_reports WHERE id = ANY(?)"),
            java.util.Map.entry("User", "SELECT id, full_name || ' (' || email || ')' FROM users WHERE id = ANY(?)"),
            java.util.Map.entry("Alert", "SELECT a.id, a.title || ' · ' || m.code FROM alerts a JOIN machines m ON m.id = a.machine_id WHERE a.id = ANY(?)"),
            java.util.Map.entry("Payment", "SELECT p.id, o.order_code FROM payments p JOIN orders o ON o.id = p.order_id WHERE p.id = ANY(?)"),
            java.util.Map.entry("Order", "SELECT id, order_code FROM orders WHERE id = ANY(?)"),
            java.util.Map.entry("MAINTENANCE_PLAN", "SELECT id, title FROM maintenance_plans WHERE id = ANY(?)"),
            java.util.Map.entry("WorkOrderTask", "SELECT t.id, w.code || ' · ngăn ' || s.slot_code FROM work_order_tasks t JOIN work_orders w ON w.id = t.work_order_id"
                    + " JOIN machine_slots s ON s.id = t.slot_id WHERE t.id = ANY(?)"),
            java.util.Map.entry("RestockLine", "SELECT l.id, w.code || ' · ngăn ' || s.slot_code FROM restock_lines l JOIN work_orders w ON w.id = l.work_order_id"
                    + " JOIN machine_slots s ON s.id = l.slot_id WHERE l.id = ANY(?)"),
            java.util.Map.entry("MaintenanceCommand", "SELECT id, command_code FROM maintenance_commands WHERE id = ANY(?)"),
            java.util.Map.entry("DispenseCommand", "SELECT id, command_code FROM dispense_commands WHERE id = ANY(?)"));

    private java.util.Map<UUID, String> labels(java.util.List<AuditLog> rows) {
        java.util.Map<UUID, String> out = new java.util.HashMap<>();
        rows.stream().collect(java.util.stream.Collectors.groupingBy(AuditLog::getEntityType, java.util.stream.Collectors.mapping(AuditLog::getEntityId,
                java.util.stream.Collectors.toSet()))).forEach((type, ids) -> {
            String sql = LABELS.get(type);
            if (sql == null || ids.isEmpty()) return;
            jdbc.query(con -> {
                var statement = con.prepareStatement(sql);
                statement.setArray(1, con.createArrayOf("uuid", ids.toArray()));
                return statement;
            }, rs -> {
                out.put(rs.getObject(1, UUID.class), rs.getString(2));
            });
        });
        return out;
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_AUDIT_LOG_READ)
    public AuditLogPageResponse search(String action, String entityType, UUID entityId, UUID userId, Instant from, Instant to, int page, int size) {
        TimeRange.checkPage(page, size, MAX_PAGE_SIZE);
        TimeRange range = TimeRange.of(from, to);
        var result = audits.search(blankToNull(action), blankToNull(entityType), entityId, userId, range.from(), range.to(),
                PageRequest.of(page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))));
        var labels = labels(result.getContent());
        return new AuditLogPageResponse(result.getContent().stream().map(row -> toResponse(row, labels.get(row.getEntityId()))).toList(),
                page, size, result.getTotalElements(), result.getTotalPages());
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_AUDIT_LOG_READ)
    public AuditLogResponse get(UUID id) {
        var row = audits.findWithUserById(id).orElseThrow(() -> new ResourceNotFoundException("Audit log entry not found"));
        return toResponse(row, labels(java.util.List.of(row)).get(row.getEntityId()));
    }

    private static AuditLogResponse toResponse(AuditLog row, String targetLabel) {
        var user = row.getUser();
        return new AuditLogResponse(row.getId(), row.getAction(), row.getEntityType(), row.getEntityId(), user == null ? null : user.getId(),
                user == null ? null : user.getEmail(), user == null ? SYSTEM : user.getEmail(), row.getOldValue(), row.getNewValue(),
                row.getIpAddress(), row.getCreatedAt(), targetLabel);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
