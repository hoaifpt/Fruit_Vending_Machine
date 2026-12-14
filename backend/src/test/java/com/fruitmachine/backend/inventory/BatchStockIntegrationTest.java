package com.fruitmachine.backend.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.support.AbstractOrderIntegrationTest;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Issue #128: stock per batch and its summary. */
class BatchStockIntegrationTest extends AbstractOrderIntegrationTest {
    static final String BASE = "/api/v1/inventory/batch-stock";

    void status(UUID batch, int n, String status) {
        jdbc.update("UPDATE inventory_items SET status = ?, sold_at = CASE WHEN ? = 'SOLD' THEN GREATEST(now(), loaded_at) END, "
                + "removed_at = CASE WHEN ? = 'REMOVED' THEN GREATEST(now(), loaded_at) END "
                + "WHERE id IN (SELECT id FROM inventory_items WHERE batch_id = ? AND status = 'AVAILABLE' ORDER BY id LIMIT ?)", status, status, status, batch, n);
    }

    void expire(UUID batch) {
        jdbc.update("UPDATE product_batches SET manufactured_at = now() - interval '3 days', expires_at = now() - interval '1 hour' WHERE id = ?", batch);
    }

    JsonNode row(JsonNode page, UUID batch) {
        for (JsonNode r : page.path("content")) if (r.path("batchId").asText().equals(batch.toString())) return r;
        throw new AssertionError("batch " + batch + " not listed");
    }

    @Test
    void stockPerBatchCountsEveryStatusAndTheSummaryAddsItUp() throws Exception {
        UUID product = createProduct("Lô 128", "35000"), machine = fixtures.machine(admin.token()), slot = createSlot(machine, "A", 20);
        UUID loadedSome = fixtures.batch(product, 5, admin.token()), expired = fixtures.batch(product, 4, admin.token()),
                empty = fixtures.batch(product, 2, admin.token()), soon = fixtures.batch(product, 6, admin.token());
        load(loadedSome, slot, 3);
        status(loadedSome, 1, "SOLD");
        status(loadedSome, 1, "REMOVED");
        load(empty, slot, 2);
        status(empty, 2, "SOLD");
        expire(expired);
        jdbc.update("UPDATE product_batches SET expires_at = ? WHERE id = ?", Timestamp.from(clock.instant().plus(Duration.ofDays(5))), loadedSome);
        jdbc.update("UPDATE product_batches SET expires_at = ? WHERE id = ?", Timestamp.from(clock.instant().plus(Duration.ofDays(1))), soon);

        var page = fixtures.api("GET", BASE + "?productId=" + product, null, staff.token(), 200);
        assertThat(page.path("totalElements").asLong()).isEqualTo(4);
        var some = row(page, loadedSome);
        assertThat(List.of(some.path("declared").asLong(), some.path("loaded").asLong(), some.path("inMachine").asLong(), some.path("sold").asLong(),
                some.path("removed").asLong(), some.path("remaining").asLong())).containsExactly(5L, 3L, 1L, 1L, 1L, 2L);
        assertThat(some.path("productSku").asText()).isNotBlank();
        assertThat(row(page, expired).path("expired").asBoolean()).isTrue();
        assertThat(row(page, empty).path("remaining").asLong()).isZero();
        // More bowls than declared (legacy data) never gives a negative remaining.
        jdbc.update("UPDATE product_batches SET quantity = 1 WHERE id = ?", empty);
        assertThat(row(fixtures.api("GET", BASE + "?productId=" + product, null, staff.token(), 200), empty).path("remaining").asLong()).isZero();

        // Default sort: first expiry first.
        assertThat(page.path("content").findValuesAsText("batchId")).first().isEqualTo(expired.toString());
        var byRemaining = fixtures.api("GET", BASE + "?productId=" + product + "&sort=remaining,desc", null, staff.token(), 200);
        assertThat(byRemaining.path("content").findValuesAsText("batchId")).first().isEqualTo(soon.toString());
        assertThat(fixtures.api("GET", BASE + "?productId=" + product + "&stock=IN_STOCK", null, staff.token(), 200).path("content").findValuesAsText("batchId"))
                .containsExactlyInAnyOrder(loadedSome.toString(), soon.toString());
        assertThat(fixtures.api("GET", BASE + "?productId=" + product + "&stock=EXPIRED_IN_STOCK", null, staff.token(), 200).path("content").findValuesAsText("batchId"))
                .containsExactly(expired.toString());
        assertThat(fixtures.api("GET", BASE + "?productId=" + product + "&stock=empty", null, staff.token(), 200).path("content").findValuesAsText("batchId"))
                .containsExactly(empty.toString());
        var paged = fixtures.api("GET", BASE + "?productId=" + product + "&size=3&page=1", null, staff.token(), 200);
        assertThat(paged.path("content")).hasSize(1);
        assertThat(paged.path("totalElements").asLong()).isEqualTo(4);
        assertThat(paged.path("totalPages").asInt()).isEqualTo(2);
        for (String bad : List.of("stock=SOON", "sort=name", "sort=expiresAt,up", "size=101", "page=-1"))
            fixtures.response("GET", BASE + "?productId=" + product + "&" + bad, null, staff.token(), 400);

        var summary = fixtures.api("GET", BASE + "/summary?productId=" + product, null, staff.token(), 200);
        assertThat(summary.path("asOf").asText()).isNotBlank();
        assertThat(summary.path("batchesInStock").asLong()).isEqualTo(2);
        assertThat(summary.path("boxesInStock").asLong()).isEqualTo(8);
        assertThat(summary.path("boxesExpiringSoon").asLong()).as("inside boxesInStock").isEqualTo(6);
        assertThat(summary.path("boxesExpired").asLong()).isEqualTo(4);
        fixtures.response("GET", BASE, null, null, 401);
    }

    @Test
    void v45AddsTheLineBatchThePlanUnitAndTheBatchStatusIndex() {
        assertThat(jdbc.queryForObject("SELECT is_nullable FROM information_schema.columns WHERE table_name = 'restock_lines' AND column_name = 'batch_id'", String.class))
                .isEqualTo("YES");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_indexes WHERE indexname IN ('ix_restock_lines_batch', 'ix_inventory_items_batch_status')", Long.class))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM maintenance_plans WHERE repeat_unit IS NOT NULL", Long.class)).as("old plans keep counting days").isZero();
        assertThat(jdbc.queryForObject("SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = 'ck_maintenance_plans_repeat_unit'", String.class))
                .contains("DAILY", "WEEKLY", "MONTHLY", "YEARLY");
    }
}
