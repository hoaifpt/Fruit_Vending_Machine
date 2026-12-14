package com.fruitmachine.backend.inventory.service;

import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.inventory.dto.BatchStockResponse;
import com.fruitmachine.backend.security.permission.Permissions;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Issue #128: stock per batch, counted in the database (one grouped join), filtered, sorted and paged there. */
@Service
@RequiredArgsConstructor
public class BatchStockService {
    /** Batches expiring within this time count as expiring soon in the summary. */
    public static final Duration EXPIRING_SOON = Duration.ofDays(2);
    private static final Map<String, String> SORTS = Map.of("expiresAt", "expires_at", "remaining", "remaining", "batchCode", "batch_code", "createdAt", "created_at");
    private static final Map<String, String> FILTERS = Map.of(
            "IN_STOCK", "NOT expired AND remaining > 0", "EXPIRED_IN_STOCK", "expired AND remaining > 0", "EMPTY", "remaining = 0");
    private static final String ROWS = """
            SELECT b.id, b.batch_code, p.id AS product_id, p.sku, p.name, b.manufactured_at, b.expires_at, b.expires_at <= ? AS expired, b.sale_blocked,
                   b.quantity AS declared, coalesce(c.loaded, 0) AS loaded, coalesce(c.in_machine, 0) AS in_machine, coalesce(c.sold, 0) AS sold,
                   coalesce(c.removed, 0) AS removed, greatest(0, b.quantity - coalesce(c.loaded, 0)) AS remaining, b.created_at
            FROM product_batches b JOIN products p ON p.id = b.product_id
            LEFT JOIN (SELECT batch_id, sum(n) AS loaded,
                              sum(n) FILTER (WHERE status IN ('AVAILABLE', 'RESERVED', 'EXPIRED', 'DISPENSE_FAILED')) AS in_machine,
                              sum(n) FILTER (WHERE status = 'SOLD') AS sold, sum(n) FILTER (WHERE status = 'REMOVED') AS removed
                       FROM (SELECT batch_id, status, count(*) AS n FROM inventory_items GROUP BY batch_id, status) g GROUP BY batch_id) c ON c.batch_id = b.id
            WHERE (CAST(? AS uuid) IS NULL OR b.product_id = CAST(? AS uuid))""";

    private final JdbcTemplate jdbc;
    private final Clock clock;

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    public com.fruitmachine.backend.inventory.dto.BatchStockPage page(int page, int size, UUID productId, String stock, String sort) {
        if (page < 0 || size < 1 || size > 100) throw new BadRequestException("Page must be nonnegative and size between 1 and 100");
        String filter = "";
        if (stock != null) {
            String condition = FILTERS.get(stock.toUpperCase(Locale.ROOT));
            if (condition == null) throw new BadRequestException("Unknown stock filter", Map.of("stock", "IN_STOCK, EXPIRED_IN_STOCK or EMPTY"));
            filter = " WHERE " + condition;
        }
        String[] parts = (sort == null || sort.isBlank() ? "expiresAt,asc" : sort).split(",", -1);
        String column = SORTS.get(parts[0]);
        if (column == null || parts.length > 2 || (parts.length == 2 && !List.of("asc", "desc").contains(parts[1].toLowerCase(Locale.ROOT))))
            throw new BadRequestException("Invalid batch stock sort", Map.of("sort", "expiresAt, remaining, batchCode or createdAt; then asc or desc"));
        String direction = parts.length == 2 ? parts[1].toUpperCase(Locale.ROOT) : "ASC";
        Timestamp now = Timestamp.from(clock.instant());
        String from = "FROM (" + ROWS + ") s" + filter;
        String id = productId == null ? null : productId.toString();
        long total = jdbc.queryForObject("SELECT count(*) " + from, Long.class, now, id, id);
        List<BatchStockResponse> rows = jdbc.query("SELECT * " + from + " ORDER BY " + column + " " + direction + ", id LIMIT ? OFFSET ?",
                (rs, n) -> new BatchStockResponse(rs.getObject("id", UUID.class), rs.getString("batch_code"), rs.getObject("product_id", UUID.class), rs.getString("sku"),
                        rs.getString("name"), rs.getTimestamp("manufactured_at").toInstant(), rs.getTimestamp("expires_at").toInstant(), rs.getBoolean("expired"),
                        rs.getBoolean("sale_blocked"), rs.getLong("declared"), rs.getLong("loaded"), rs.getLong("in_machine"), rs.getLong("sold"), rs.getLong("removed"),
                        rs.getLong("remaining")),
                now, id, id, size, (long) page * size);
        return new com.fruitmachine.backend.inventory.dto.BatchStockPage(new ArrayList<>(rows), page, size, total, (int) ((total + size - 1) / size));
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    public com.fruitmachine.backend.inventory.dto.BatchStockSummary summary(UUID productId) {
        Instant now = clock.instant();
        String id = productId == null ? null : productId.toString();
        return jdbc.queryForObject("""
                SELECT count(*) FILTER (WHERE NOT expired AND remaining > 0) AS batches,
                       coalesce(sum(remaining) FILTER (WHERE NOT expired), 0) AS boxes,
                       coalesce(sum(remaining) FILTER (WHERE NOT expired AND expires_at <= ?), 0) AS soon,
                       coalesce(sum(remaining) FILTER (WHERE expired), 0) AS expired_boxes
                FROM (""" + ROWS + ") s",
                (rs, n) -> new com.fruitmachine.backend.inventory.dto.BatchStockSummary(now, rs.getLong("batches"), rs.getLong("boxes"), rs.getLong("soon"), rs.getLong("expired_boxes")),
                Timestamp.from(now.plus(EXPIRING_SOON)), Timestamp.from(now), id, id);
    }
}
