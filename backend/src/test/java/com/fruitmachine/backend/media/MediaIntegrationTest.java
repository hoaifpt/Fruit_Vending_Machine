package com.fruitmachine.backend.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.media.entity.MediaFile;
import com.fruitmachine.backend.media.enums.MediaKind;
import com.fruitmachine.backend.media.job.MediaCleanupJob;
import com.fruitmachine.backend.media.job.ReportPhotoMigrationRunner;
import com.fruitmachine.backend.media.service.ImageProcessor;
import com.fruitmachine.backend.media.service.MediaService;
import com.fruitmachine.backend.media.storage.InMemoryMediaStorage;
import com.fruitmachine.backend.media.storage.MediaStorage;
import com.fruitmachine.backend.support.AbstractOrderIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Issue #80 with the in-memory storage of the test profile: product / machine images, catalog and /kiosk/me URLs, audit, outage (503),
 * rollback cleanup, the cleanup job and the one-off move of BYTEA report photos. The Azure behaviour itself: AzuriteMediaStorageTest.
 */
@ExtendWith(OutputCaptureExtension.class)
class MediaIntegrationTest extends AbstractOrderIntegrationTest {
    @Autowired MediaStorage mediaStorage;
    @Autowired MediaService media;
    @Autowired ImageProcessor processor;
    @Autowired TransactionTemplate transactions;
    @Autowired MediaCleanupJob cleanup;
    @Autowired ReportPhotoMigrationRunner migration;

    InMemoryMediaStorage storage() {
        return (InMemoryMediaStorage) mediaStorage;
    }

    @AfterEach
    void storageBackUp() {
        storage().setAvailable(true);
    }

    // ---- product images ----

    @Test
    void adminUploadsReplacesAndRemovesAProductImageWithAudit(CapturedOutput output) throws Exception {
        UUID product = createProduct("Media mango", "30000");
        JsonNode first = upload("products", product, "renamed.jpg", "image/jpeg", MediaFixtures.image("png", 2400, 1200), admin.token(), 200).path("data");
        String prefix = InMemoryMediaStorage.BASE_URL + "/catalog/products/" + product + "/";
        assertThat(first.path("imageUrl").asText()).startsWith(prefix).endsWith(".png");
        assertThat(first.path("thumbnailUrl").asText()).startsWith(prefix).endsWith("-thumb.png");
        MediaFile firstMedia = mediaOf("products", product);
        assertThat(firstMedia.getKind()).isEqualTo(MediaKind.PRODUCT_IMAGE);
        assertThat(firstMedia.getContainer()).isEqualTo("catalog");
        assertThat(firstMedia.getWidth()).isEqualTo(1600);
        assertThat(firstMedia.getHeight()).isEqualTo(800);
        assertThat(firstMedia.getUploadedBy()).isEqualTo(admin.id());
        var blob = storage().get("catalog", firstMedia.getBlobName()).orElseThrow();
        assertThat(blob.contentType()).isEqualTo("image/png");
        assertThat(blob.cacheControl()).isEqualTo("public, max-age=31536000, immutable");
        assertThat(firstMedia.getSizeBytes()).isEqualTo(blob.bytes().length);
        assertThat(storage().contains("catalog", firstMedia.getThumbnailBlobName())).isTrue();
        assertThat(fixtures.api("GET", "/api/v1/products/" + product, null, staff.token(), 200).path("imageUrl").asText())
                .isEqualTo(first.path("imageUrl").asText());

        JsonNode second = upload("products", product, "b.jpg", "image/jpeg", MediaFixtures.image("jpg", 300, 200), admin.token(), 200).path("data");
        assertThat(second.path("imageUrl").asText()).isNotEqualTo(first.path("imageUrl").asText()).endsWith(".jpg");
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM media_files WHERE id=?", Boolean.class, firstMedia.getId())).isTrue();
        // Soft delete only: the blob stays until the cleanup job (cached URLs keep working for a while).
        assertThat(storage().contains("catalog", firstMedia.getBlobName())).isTrue();
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action='PRODUCT_IMAGE_UPDATED' AND entity_id=?", product)).isEqualTo(2);
        String audit = jdbc.queryForObject("SELECT old_value::text FROM audit_logs WHERE action='PRODUCT_IMAGE_UPDATED' AND entity_id=?"
                + " AND old_value IS NOT NULL", String.class, product);
        assertThat(audit).contains(firstMedia.getId().toString()).doesNotContain("https://");

        JsonNode removed = fixtures.api("DELETE", "/api/v1/products/" + product + "/image", null, admin.token(), 200);
        assertThat(removed.path("imageUrl").isNull()).isTrue();
        assertThat(removed.path("thumbnailUrl").isNull()).isTrue();
        fixtures.api("DELETE", "/api/v1/products/" + product + "/image", null, admin.token(), 200);
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action='PRODUCT_IMAGE_REMOVED' AND entity_id=?", product)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM media_files WHERE blob_name LIKE ? AND deleted_at IS NULL", "products/" + product + "/%")).isZero();
        assertThat(output.getAll()).doesNotContain("AccountKey", "sig=");
    }

    @Test
    void staffAndBadUploadsAreRejectedWithoutStoringAnything() throws Exception {
        UUID product = createProduct("Media rejected", "10000");
        long before = count("SELECT count(*) FROM media_files");
        upload("products", product, "a.png", "image/png", MediaFixtures.image("png", 20, 20), staff.token(), 403);
        assertThat(fixtures.response("DELETE", "/api/v1/products/" + product + "/image", null, staff.token(), 403)).isNotNull();
        JsonNode text = upload("products", product, "photo.jpg", "image/jpeg", "this is not an image".getBytes(StandardCharsets.UTF_8), admin.token(), 400);
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(text).path("file").asText()).contains("JPEG or PNG");
        // Issue #147: the field carries the image code and the allowed types.
        JsonNode file = com.fruitmachine.backend.support.ErrorBodies.field(text, "file");
        assertThat(text.path("code").asText()).isEqualTo("VALIDATION_FAILED");
        assertThat(file.path("code").asText()).isEqualTo("IMAGE_TYPE_UNSUPPORTED");
        assertThat(file.path("params").path("allowed").toString()).contains("image/jpeg", "image/png");
        upload("products", product, "empty.png", "image/png", new byte[0], admin.token(), 400);
        upload("products", UUID.randomUUID(), "a.png", "image/png", MediaFixtures.image("png", 20, 20), admin.token(), 404);
        upload("machines", UUID.randomUUID(), "a.png", "image/png", MediaFixtures.image("png", 20, 20), admin.token(), 404);
        assertThat(count("SELECT count(*) FROM media_files")).isEqualTo(before);
    }

    @Test
    void storageOutageIs503AndLeavesNoRow() throws Exception {
        UUID product = createProduct("Media outage", "10000");
        long before = count("SELECT count(*) FROM media_files");
        storage().setAvailable(false);
        JsonNode error = upload("products", product, "a.png", "image/png", MediaFixtures.image("png", 20, 20), admin.token(), 503);
        assertThat(error.path("message").asText()).startsWith("MEDIA_STORAGE_UNAVAILABLE");
        assertThat(count("SELECT count(*) FROM media_files")).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT image_media_id FROM products WHERE id=?", UUID.class, product)).isNull();
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action='PRODUCT_IMAGE_UPDATED' AND entity_id=?", product)).isZero();
    }

    @Test
    void aRolledBackTransactionDeletesTheUploadedBlobs() {
        var image = processor.process(MediaFixtures.image("jpg", 50, 50));
        UUID owner = UUID.randomUUID();
        MediaFile[] stored = new MediaFile[1];
        transactions.executeWithoutResult(status -> {
            stored[0] = media.store(MediaKind.CUSTOMER_REPORT_PHOTO, image, owner, null);
            assertThat(storage().contains("private", stored[0].getBlobName())).isTrue();
            status.setRollbackOnly();
        });
        assertThat(storage().contains("private", stored[0].getBlobName())).isFalse();
        assertThat(storage().contains("private", stored[0].getThumbnailBlobName())).isFalse();
        assertThat(count("SELECT count(*) FROM media_files WHERE id=?", stored[0].getId())).isZero();
    }

    // ---- legacy URL and kiosk catalog ----

    @Test
    void theKioskCatalogShowsTheUploadedImageElseTheLegacyUrl() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        UUID legacy = createProduct("Media legacy", "20000"), uploaded = createProduct("Media uploaded", "21000");
        fixtures.api("PUT", "/api/v1/products/" + legacy, Map.of("name", "Media legacy", "price", 20000, "imageUrl", "https://example.com/legacy.jpg"),
                admin.token(), 200);
        fixtures.api("PUT", "/api/v1/products/" + uploaded, Map.of("name", "Media uploaded", "price", 21000, "imageUrl", "https://example.com/old.jpg"),
                admin.token(), 200);
        UUID slotA = createSlot(machine, "A", 5), slotB = createSlot(machine, "B", 5);
        load(fixtures.batch(legacy, 2, admin.token()), slotA, 1);
        load(fixtures.batch(uploaded, 2, admin.token()), slotB, 1);
        String imageUrl = upload("products", uploaded, "a.png", "image/png", MediaFixtures.image("png", 40, 40), admin.token(), 200)
                .path("data").path("imageUrl").asText();
        String key = issueKey(machine);

        JsonNode catalog = kioskData("GET", "/api/v1/kiosk/catalog", key, null, 200);
        assertThat(item(catalog, legacy).path("imageUrl").asText()).isEqualTo("https://example.com/legacy.jpg");
        assertThat(item(catalog, legacy).path("thumbnailUrl").isNull()).isTrue();
        assertThat(item(catalog, uploaded).path("imageUrl").asText()).isEqualTo(imageUrl);
        assertThat(item(catalog, uploaded).path("thumbnailUrl").asText()).endsWith("-thumb.png");

        fixtures.api("DELETE", "/api/v1/products/" + uploaded + "/image", null, admin.token(), 200);
        catalog = kioskData("GET", "/api/v1/kiosk/catalog", key, null, 200);
        assertThat(item(catalog, uploaded).path("imageUrl").asText()).isEqualTo("https://example.com/old.jpg");
        assertThat(item(catalog, uploaded).path("thumbnailUrl").isNull()).isTrue();
        assertThat(fixtures.api("GET", "/api/v1/products/" + uploaded, null, admin.token(), 200).path("imageUrl").asText())
                .isEqualTo("https://example.com/old.jpg");
    }

    // ---- machine images ----

    @Test
    void machineImagesAppearInAdminResponsesAndKioskMe() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        String key = issueKey(machine);
        assertThat(kioskData("GET", "/api/v1/kiosk/me", key, null, 200).path("imageUrl").isNull()).isTrue();
        upload("machines", machine, "front.png", "image/png", MediaFixtures.image("png", 20, 20), staff.token(), 403);
        JsonNode updated = upload("machines", machine, "front.jpg", "image/jpeg", MediaFixtures.image("jpg", 640, 480), admin.token(), 200).path("data");
        String prefix = InMemoryMediaStorage.BASE_URL + "/catalog/machines/" + machine + "/";
        assertThat(updated.path("imageUrl").asText()).startsWith(prefix).endsWith(".jpg");
        assertThat(updated.path("thumbnailUrl").asText()).startsWith(prefix).endsWith("-thumb.jpg");
        assertThat(fixtures.api("GET", "/api/v1/machines/" + machine, null, staff.token(), 200).path("imageUrl").asText())
                .isEqualTo(updated.path("imageUrl").asText());
        JsonNode me = kioskData("GET", "/api/v1/kiosk/me", key, null, 200);
        assertThat(me.path("imageUrl").asText()).isEqualTo(updated.path("imageUrl").asText());
        assertThat(me.path("thumbnailUrl").asText()).isEqualTo(updated.path("thumbnailUrl").asText());
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action='MACHINE_IMAGE_UPDATED' AND entity_id=?", machine)).isEqualTo(1);

        assertThat(fixtures.api("DELETE", "/api/v1/machines/" + machine + "/image", null, admin.token(), 200).path("imageUrl").isNull()).isTrue();
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action='MACHINE_IMAGE_REMOVED' AND entity_id=?", machine)).isEqualTo(1);
        assertThat(kioskData("GET", "/api/v1/kiosk/me", key, null, 200).path("imageUrl").isNull()).isTrue();
    }

    // ---- cleanup job ----

    @Test
    void theCleanupJobRemovesBlobsOfImagesDeletedMoreThanSevenDaysAgo(CapturedOutput output) throws Exception {
        UUID product = createProduct("Media cleanup", "10000");
        upload("products", product, "a.png", "image/png", MediaFixtures.image("png", 30, 30), admin.token(), 200);
        MediaFile old = mediaOf("products", product);
        upload("products", product, "b.png", "image/png", MediaFixtures.image("png", 31, 31), admin.token(), 200);
        MediaFile recent = mediaOf("products", product);
        fixtures.api("DELETE", "/api/v1/products/" + product + "/image", null, admin.token(), 200);
        Instant now = Instant.now();
        jdbc.update("UPDATE media_files SET deleted_at = ? WHERE id = ?", java.sql.Timestamp.from(now.minusSeconds(8 * 86400)), old.getId());
        jdbc.update("UPDATE media_files SET deleted_at = ? WHERE id = ?", java.sql.Timestamp.from(now.minusSeconds(6 * 86400)), recent.getId());

        assertThat(cleanup.purge(now)).isGreaterThanOrEqualTo(1);
        assertThat(storage().contains("catalog", old.getBlobName())).isFalse();
        assertThat(storage().contains("catalog", old.getThumbnailBlobName())).isFalse();
        assertThat(jdbc.queryForObject("SELECT purged_at IS NOT NULL FROM media_files WHERE id=?", Boolean.class, old.getId())).isTrue();
        assertThat(storage().contains("catalog", recent.getBlobName())).isTrue();
        assertThat(jdbc.queryForObject("SELECT purged_at IS NULL FROM media_files WHERE id=?", Boolean.class, recent.getId())).isTrue();
        assertThat(cleanup.purge(now)).isZero();

        // Orphans are only counted and reported.
        storage().putRaw("catalog", "products/orphan/" + UUID.randomUUID() + ".png", new byte[] {1});
        assertThat(cleanup.orphanCheck()).isGreaterThanOrEqualTo(1);
        assertThat(output.getAll()).contains("Media orphan check");
    }

    // ---- one-off move of BYTEA report photos ----

    @Test
    void legacyReportPhotosAreMovedIdempotently(CapturedOutput output) throws Exception {
        UUID machine = fixtures.machine(admin.token());
        UUID report = jdbc.queryForObject("INSERT INTO customer_reports (code, machine_id, type, description, verdict, status, source_ip_hash)"
                + " VALUES (?, ?, 'MACHINE_FAULT', 'legacy', 'NOT_APPLICABLE', 'NEW', 'x') RETURNING id", UUID.class,
                "RPT-M-" + UUID.randomUUID().toString().substring(0, 8), machine);
        byte[] png = MediaFixtures.image("png", 40, 30);
        UUID first = insertLegacyPhoto(report, "image/png", png);
        UUID second = insertLegacyPhoto(report, "image/jpeg", MediaFixtures.image("jpg", 2000, 1000));
        UUID broken = insertLegacyPhoto(report, "image/png", "not an image at all".getBytes(StandardCharsets.UTF_8));

        var result = migration.migrate();
        assertThat(result.moved()).isGreaterThanOrEqualTo(2);
        assertThat(result.failed()).isGreaterThanOrEqualTo(1);
        for (UUID id : new UUID[] {first, second}) {
            Map<String, Object> row = jdbc.queryForMap("SELECT p.data, p.media_id, p.size_bytes, m.size_bytes AS media_size, m.kind, m.container, m.blob_name"
                    + " FROM customer_report_photos p JOIN media_files m ON m.id = p.media_id WHERE p.id=?", id);
            assertThat(row.get("data")).isNull();
            assertThat(row.get("kind")).isEqualTo("CUSTOMER_REPORT_PHOTO");
            assertThat(row.get("container")).isEqualTo("private");
            assertThat(row.get("size_bytes")).isEqualTo(row.get("media_size"));
            assertThat((String) row.get("blob_name")).startsWith("customer-reports/" + report + "/");
            var blob = storage().get("private", (String) row.get("blob_name")).orElseThrow();
            assertThat(blob.cacheControl()).isEqualTo("private, no-store");
        }
        assertThat(jdbc.queryForObject("SELECT width FROM media_files m JOIN customer_report_photos p ON p.media_id = m.id WHERE p.id=?",
                Integer.class, second)).isEqualTo(1600);
        assertThat(jdbc.queryForObject("SELECT data IS NOT NULL AND media_id IS NULL FROM customer_report_photos WHERE id=?", Boolean.class, broken)).isTrue();

        long media = count("SELECT count(*) FROM media_files");
        var again = migration.migrate();
        assertThat(again.moved()).isZero();
        assertThat(count("SELECT count(*) FROM media_files")).isEqualTo(media);
        // The moved photo is now served through a signed URL.
        MvcResult photo = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/api/v1/customer-reports/" + report + "/photos/" + first).header("Authorization", "Bearer " + admin.token())).andReturn();
        assertThat(photo.getResponse().getStatus()).isEqualTo(302);
        assertThat(output.getAll()).doesNotContain("test-signature");
    }

    private UUID insertLegacyPhoto(UUID report, String type, byte[] data) {
        return jdbc.queryForObject("INSERT INTO customer_report_photos (report_id, content_type, size_bytes, data) VALUES (?, ?, ?, ?) RETURNING id",
                UUID.class, report, type, data.length, data);
    }

    // ---- helpers ----

    private JsonNode upload(String collection, UUID id, String name, String type, byte[] bytes, String token, int expected) throws Exception {
        MvcResult result = mvc.perform(multipart(HttpMethod.PUT, "/api/v1/" + collection + "/" + id + "/image")
                .file(new MockMultipartFile("file", name, type, bytes)).header("Authorization", "Bearer " + token)).andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(expected);
        String body = result.getResponse().getContentAsString();
        return body.isEmpty() ? json.createObjectNode() : json.readTree(body);
    }

    private MediaFile mediaOf(String collection, UUID id) {
        UUID mediaId = jdbc.queryForObject("SELECT image_media_id FROM " + collection + " WHERE id=?", UUID.class, id);
        return transactions.execute(status -> {
            var file = new MediaFile();
            Map<String, Object> row = jdbc.queryForMap("SELECT * FROM media_files WHERE id=?", mediaId);
            file.setId(mediaId);
            file.setKind(MediaKind.valueOf((String) row.get("kind")));
            file.setContainer((String) row.get("container"));
            file.setBlobName((String) row.get("blob_name"));
            file.setThumbnailBlobName((String) row.get("thumbnail_blob_name"));
            file.setSizeBytes((Integer) row.get("size_bytes"));
            file.setWidth((Integer) row.get("width"));
            file.setHeight((Integer) row.get("height"));
            file.setUploadedBy((UUID) row.get("uploaded_by"));
            return file;
        });
    }

    private static JsonNode item(JsonNode catalog, UUID productId) {
        for (JsonNode p : catalog.path("products")) if (p.path("productId").asText().equals(productId.toString())) return p;
        throw new AssertionError("product not in catalog: " + productId);
    }

    private long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }
}
