package com.fruitmachine.backend.workorder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.alert.enums.AlertType;
import com.fruitmachine.backend.alert.service.AlertService;
import com.fruitmachine.backend.alert.service.AlertSpec;
import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.media.MediaFixtures;
import com.fruitmachine.backend.media.storage.InMemoryMediaStorage;
import com.fruitmachine.backend.media.storage.MediaStorage;
import com.fruitmachine.backend.support.AbstractOrderIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Issues #82, #109: photo evidence while working, checklists and when they hold back the check-out, flags, plan checklist
 * templates. Small limits keep the limit tests short.
 */
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {
    "app.work-order.evidence.max-attachments=7",
    "app.work-order.evidence.uploads-per-minute=9"
})
class WorkOrderEvidenceIntegrationTest extends AbstractOrderIntegrationTest {
    static final String BASE = "/api/v1/work-orders";
    static final AtomicInteger SIZE = new AtomicInteger(101);

    @Autowired MediaStorage mediaStorage;
    @Autowired SlidingWindowRateLimiter limiter;
    @Autowired AlertService alertService;
    @Autowired TransactionTemplate transactions;

    @BeforeEach
    void freshLimits() {
        limiter.reset();
    }

    @AfterEach
    void storageBackUp() {
        ((InMemoryMediaStorage) mediaStorage).setAvailable(true);
    }

    // ---- helpers ----

    UUID machine() throws Exception {
        return fixtures.machine(admin.token());
    }

    JsonNode create(String type, UUID machine, UUID assignee) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>(Map.of("type", type, "machineId", machine, "title", "Evidence " + type));
        if (assignee != null) body.put("assigneeId", assignee);
        return fixtures.api("POST", BASE, body, admin.token(), 201);
    }

    static String path(JsonNode order, String action) {
        return BASE + "/" + order.path("id").asText() + (action == null ? "" : "/" + action);
    }

    JsonNode reload(JsonNode order) throws Exception {
        return fixtures.api("GET", path(order, null), null, admin.token(), 200);
    }

    /** A distinct image per call, so no upload is flagged as a duplicate by accident. */
    static byte[] photo() {
        return MediaFixtures.image("png", SIZE.getAndIncrement(), 37);
    }

    /** A JPEG whose EXIF capture time is now (business zone), like a phone camera photo. */
    byte[] cameraPhoto(Duration age) {
        String taken = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss").withZone(ZoneId.of("Asia/Ho_Chi_Minh")).format(clock.instant().minus(age));
        return MediaFixtures.withExif(MediaFixtures.image("jpg", SIZE.getAndIncrement(), 41), 1, taken, "+07:00");
    }

    MvcResult uploadCall(JsonNode order, String phase, String itemId, byte[] bytes, String token) throws Exception {
        var request = multipart(path(order, "attachments")).file(new MockMultipartFile("file", "photo.jpg", "image/jpeg", bytes))
                .header("Authorization", "Bearer " + token);
        if (phase != null) request.param("phase", phase);
        if (itemId != null) request.param("checklistItemId", itemId);
        return mvc.perform(request).andReturn();
    }

    JsonNode upload(JsonNode order, String phase, String itemId, byte[] bytes, String token, int expected) throws Exception {
        MvcResult result = uploadCall(order, phase, itemId, bytes, token);
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(expected);
        return json.readTree(result.getResponse().getContentAsString());
    }

    JsonNode upload(JsonNode order, String phase, String token) throws Exception {
        return upload(order, phase, null, photo(), token, 201).path("data");
    }

    int delete(JsonNode order, String attachmentId, String token) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.delete(path(order, "attachments") + "/" + attachmentId).header("Authorization", "Bearer " + token))
                .andReturn().getResponse().getStatus();
    }

    JsonNode checkOut(JsonNode order, String token, int expected) throws Exception {
        return fixtures.checkOut(order.path("id").asText(), Map.of("resultNote", "Đã xong"), token, expected);
    }

    void start(JsonNode order, String token) throws Exception {
        fixtures.startWork(order.path("id").asText(), token);
    }

    static String code(JsonNode error) {
        return error.path("message").asText().split(":")[0];
    }

    static List<String> keys(JsonNode node) {
        List<String> keys = new ArrayList<>();
        node.fieldNames().forEachRemaining(keys::add);
        return keys;
    }

    /** History types in API order (straight from the table: tokens expire when a test moves the clock far ahead). */
    List<String> events(JsonNode order) {
        return jdbc.queryForList("SELECT type FROM work_order_events WHERE work_order_id = ? ORDER BY created_at, id", String.class,
                UUID.fromString(order.path("id").asText()));
    }

    UUID raise(UUID machine, AlertType type) {
        String key = "WO-EVIDENCE:" + UUID.randomUUID();
        transactions.executeWithoutResult(s -> alertService.raise(new AlertSpec(type, AlertSeverity.WARNING, machine, null, null, key, "Alert " + type, "Test"),
                clock.instant().truncatedTo(ChronoUnit.MICROS)));
        return jdbc.queryForObject("SELECT id FROM alerts WHERE dedupe_key = ?", UUID.class, key);
    }

    long notifications(UUID user, JsonNode order) {
        return jdbc.queryForObject("SELECT count(*) FROM notifications WHERE user_id = ? AND work_order_id = ?", Long.class, user,
                UUID.fromString(order.path("id").asText()));
    }

    JsonNode checklist(JsonNode order, List<Map<String, Object>> items) throws Exception {
        return fixtures.api("PUT", path(order, "checklist"), Map.of("version", reload(order).path("version").asLong(), "items", items), admin.token(), 200);
    }

    // ---- uploads ----

    @Test
    void theAssigneeUploadsPrivatePhotosWhileInProgressAndOnlyTheUploaderRemovesThem(CapturedOutput output) throws Exception {
        var worker = fixtures.staff(admin.token(), PASSWORD);
        var other = fixtures.staff(admin.token(), PASSWORD);
        var order = create("MAINTENANCE", machine(), worker.id());
        assertThat(code(upload(order, "AT_MACHINE", null, photo(), worker.token(), 409))).isEqualTo("WORK_ORDER_NOT_IN_PROGRESS");
        start(order, worker.token());

        // Someone else's work order does not exist for a Staff.
        upload(order, "AT_MACHINE", null, photo(), other.token(), 404);
        fixtures.response("GET", path(order, "attachments"), null, other.token(), 404);

        var stored = upload(order, "AT_MACHINE", null, MediaFixtures.image("png", 2400, 1200), worker.token(), 201).path("data");
        String prefix = InMemoryMediaStorage.BASE_URL + "/private/work-orders/" + order.path("id").asText() + "/";
        assertThat(stored.path("url").asText()).startsWith(prefix).contains("sig=");
        assertThat(stored.path("thumbnailUrl").asText()).startsWith(prefix).contains("-thumb.").contains("sig=");
        assertThat(stored.path("phase").asText()).isEqualTo("AT_MACHINE");
        assertThat(stored.path("width").asInt()).isEqualTo(1600);
        assertThat(stored.path("uploadedBy").path("id").asText()).isEqualTo(worker.id().toString());
        UUID mediaId = jdbc.queryForObject("SELECT media_id FROM work_order_attachments WHERE id = ?", UUID.class, UUID.fromString(stored.path("id").asText()));
        var media = jdbc.queryForMap("SELECT kind, container, blob_name, uploaded_by FROM media_files WHERE id = ?", mediaId);
        assertThat(media).containsEntry("kind", "WORK_ORDER_EVIDENCE").containsEntry("container", "private").containsEntry("uploaded_by", worker.id());
        assertThat(((InMemoryMediaStorage) mediaStorage).contains("private", (String) media.get("blob_name"))).isTrue();

        // Bad input: not an image, no phase, CHECKLIST without its item, an item with another phase, an unknown item.
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(upload(order, "BEFORE", null, "not an image".getBytes(StandardCharsets.UTF_8), worker.token(), 400)).has("file")).isTrue();
        upload(order, null, null, photo(), worker.token(), 400);
        upload(order, "SELFIE", null, photo(), worker.token(), 400);
        upload(order, "CHECKLIST", null, photo(), worker.token(), 400);
        upload(order, "BEFORE", UUID.randomUUID().toString(), photo(), worker.token(), 400);
        upload(order, "CHECKLIST", UUID.randomUUID().toString(), photo(), worker.token(), 404);

        var list = fixtures.api("GET", path(order, "attachments"), null, worker.token(), 200).path("content");
        assertThat(list).extracting(a -> a.path("phase").asText()).containsExactly("CHECK_IN", "AT_MACHINE");
        assertThat(fixtures.api("GET", path(order, "attachments"), null, admin.token(), 200).path("content")).hasSize(2);

        // Issue #107: the list convention.
        var page = fixtures.api("GET", path(order, "attachments"), null, worker.token(), 200);
        assertThat(page.path("page").asInt()).isZero();
        assertThat(page.path("size").asInt()).isEqualTo(20);
        assertThat(page.path("totalElements").asLong()).isEqualTo(2);
        assertThat(page.path("totalPages").asInt()).isEqualTo(1);
        for (String ok : List.of("sort=uploadedAt,desc", "sort=phase", "size=100", "page=1"))
            fixtures.api("GET", path(order, "attachments") + "?" + ok, null, worker.token(), 200);
        for (String bad : List.of("page=-1", "size=0", "size=101", "sort=caption,asc", "sort=uploadedAt,up"))
            fixtures.response("GET", path(order, "attachments") + "?" + bad, null, worker.token(), 400);

        // Only the uploader removes, and only while IN_PROGRESS; the row and the blob stay for the audit trail.
        String attachment = stored.path("id").asText();
        assertThat(delete(order, attachment, admin.token())).isEqualTo(403);
        assertThat(delete(order, UUID.randomUUID().toString(), worker.token())).isEqualTo(404);
        assertThat(delete(order, attachment, worker.token())).isEqualTo(204);
        assertThat(delete(order, attachment, worker.token())).isEqualTo(204);
        assertThat(fixtures.api("GET", path(order, "attachments"), null, worker.token(), 200).path("content")).hasSize(1);
        // Issue #109: the check-in photo stays, and nobody adds one here.
        assertThat(delete(order, list.get(0).path("id").asText(), worker.token())).isEqualTo(409);
        for (String phase : List.of("CHECK_IN", "CHECK_OUT")) upload(order, phase, null, photo(), worker.token(), 400);
        assertThat(jdbc.queryForObject("SELECT deleted_by FROM work_order_attachments WHERE id = ?", UUID.class, UUID.fromString(attachment))).isEqualTo(worker.id());
        assertThat(((InMemoryMediaStorage) mediaStorage).contains("private", (String) media.get("blob_name"))).isTrue();
        assertThat(events(order)).containsSubsequence("CHECKED_IN", "ATTACHMENT_ADDED", "ATTACHMENT_REMOVED");

        // Storage down: 503 and no row (a new minute: every attempt above counted for the upload limit).
        clock.advance(Duration.ofMinutes(2));
        ((InMemoryMediaStorage) mediaStorage).setAvailable(false);
        assertThat(upload(order, "BEFORE", null, photo(), worker.token(), 503).path("message").asText()).startsWith("MEDIA_STORAGE_UNAVAILABLE");
        ((InMemoryMediaStorage) mediaStorage).setAvailable(true);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_order_attachments WHERE work_order_id = ?", Long.class,
                UUID.fromString(order.path("id").asText()))).isEqualTo(2);
        // Signed URLs never reach the log.
        assertThat(output.getAll()).doesNotContain("sig=");
    }

    @Test
    void attachmentsAreLimitedPerWorkOrderAndUploadsPerMinute() throws Exception {
        var worker = fixtures.staff(admin.token(), PASSWORD);
        var order = create("INCIDENT", machine(), worker.id());
        start(order, worker.token());
        // The check-in photo counts as one of the seven photos, and as one upload of this minute.
        for (int i = 0; i < 6; i++) upload(order, "AFTER", worker.token());
        assertThat(code(upload(order, "AFTER", null, photo(), worker.token(), 409))).isEqualTo("EVIDENCE_LIMIT_REACHED");
        assertThat(code(upload(order, "AFTER", null, photo(), worker.token(), 409))).isEqualTo("EVIDENCE_LIMIT_REACHED");
        // 9 uploads in this minute: the 10th is refused with Retry-After.
        MvcResult limited = uploadCall(order, "AFTER", null, photo(), worker.token());
        assertThat(limited.getResponse().getStatus()).isEqualTo(429);
        assertThat(limited.getResponse().getHeader("Retry-After")).isNotBlank();
        clock.advance(Duration.ofMinutes(2));
        assertThat(code(upload(order, "AFTER", null, photo(), worker.token(), 409))).isEqualTo("EVIDENCE_LIMIT_REACHED");
        // Issue #124: the check-out photos count too: one photo must go first.
        assertThat(code(checkOut(order, worker.token(), 409))).isEqualTo("EVIDENCE_LIMIT_REACHED");
        String last = jdbc.queryForObject("SELECT id FROM work_order_attachments WHERE work_order_id = ? AND phase = 'AFTER' AND deleted_at IS NULL ORDER BY uploaded_at DESC LIMIT 1",
                String.class, java.util.UUID.fromString(order.path("id").asText()));
        assertThat(delete(order, last, worker.token())).isEqualTo(204);
        assertThat(checkOut(order, worker.token(), 200).at("/data/status").asText()).isEqualTo("DONE");
    }

    // ---- checklist ----

    @Test
    void checklistsAreSetBeforeTheWorkAndTickedDuringIt() throws Exception {
        var worker = fixtures.staff(admin.token(), PASSWORD);
        var order = create("MAINTENANCE", machine(), worker.id());
        fixtures.response("PUT", path(order, "checklist"), Map.of("version", order.path("version").asLong(), "items", List.of(Map.of("label", "x"))), worker.token(), 403);
        fixtures.response("PUT", path(order, "checklist"), Map.of("version", order.path("version").asLong(), "items", List.of(Map.of("label", " "))), admin.token(), 400);
        assertThat(code(fixtures.response("PUT", path(order, "checklist"), Map.of("version", order.path("version").asLong() + 7, "items", List.of()), admin.token(), 409)))
                .isEqualTo("STALE_VERSION");
        checklist(order, List.of(Map.of("label", "Old item")));
        var set = checklist(order, List.of(Map.of("label", "Vệ sinh khay A", "photoRequired", true), Map.of("label", "Kiểm tra servo"),
                Map.of("label", "Ghi chú thêm", "required", false)));
        assertThat(set.path("checklist")).hasSize(3);
        assertThat(set.at("/checklist/0/position").asInt()).isEqualTo(1);
        assertThat(set.at("/checklist/0/photoRequired").asBoolean()).isTrue();
        assertThat(set.at("/checklist/2/required").asBoolean()).isFalse();
        String item = set.at("/checklist/1/id").asText();
        assertThat(code(fixtures.response("POST", path(order, "checklist/" + item + "/check"), Map.of("checked", true), worker.token(), 409)))
                .isEqualTo("WORK_ORDER_NOT_IN_PROGRESS");

        start(order, worker.token());
        assertThat(code(fixtures.response("PUT", path(order, "checklist"), Map.of("version", reload(order).path("version").asLong(), "items", List.of()), admin.token(), 409)))
                .isEqualTo("INVALID_WORK_ORDER_TRANSITION");
        var ticked = fixtures.api("POST", path(order, "checklist/" + item + "/check"), Map.of("checked", true, "note", "Servo êm"), worker.token(), 200);
        assertThat(ticked.at("/checklist/1/checked").asBoolean()).isTrue();
        assertThat(ticked.at("/checklist/1/checkedBy/id").asText()).isEqualTo(worker.id().toString());
        assertThat(ticked.at("/checklist/1/note").asText()).isEqualTo("Servo êm");
        var unticked = fixtures.api("POST", path(order, "checklist/" + item + "/check"), Map.of("checked", false), worker.token(), 200);
        assertThat(unticked.at("/checklist/1/checked").asBoolean()).isFalse();
        assertThat(unticked.at("/checklist/1/checkedAt").isNull()).isTrue();
        fixtures.response("POST", path(order, "checklist/" + UUID.randomUUID() + "/check"), Map.of("checked", true), worker.token(), 404);
        fixtures.response("POST", path(order, "checklist/" + item + "/check"), Map.of(), worker.token(), 400);
        assertThat(events(order)).containsSubsequence("UPDATED", "UPDATED", "CHECKED_IN", "CHECKLIST_CHECKED", "CHECKLIST_UNCHECKED");
    }

    // ---- flags ----

    @Test
    void reusedPhotosAndMissingOrDistantCaptureTimesAreFlaggedButNeverBlock() throws Exception {
        UUID machine = machine();
        var first = create("INCIDENT", machine, staff.id());
        var second = create("INCIDENT", machine, staff.id());
        start(first, staff.token());
        start(second, staff.token());
        byte[] same = MediaFixtures.image("png", 333, 222);
        var original = upload(first, "AFTER", null, same, staff.token(), 201).path("data");
        assertThat(original.path("flags")).extracting(JsonNode::asText).containsExactly("CAPTURE_TIME_MISSING");

        var reused = upload(second, "AFTER", null, same, staff.token(), 201).path("data");
        assertThat(reused.path("flags")).extracting(JsonNode::asText).containsExactly("CAPTURE_TIME_MISSING", "DUPLICATE_PHOTO");
        assertThat(reused.at("/duplicateOf/attachmentId").asText()).isEqualTo(original.path("id").asText());
        assertThat(reused.at("/duplicateOf/workOrderCode").asText()).isEqualTo(first.path("code").asText());

        var fresh = upload(second, "AT_MACHINE", null, cameraPhoto(Duration.ofMinutes(2)), staff.token(), 201).path("data");
        assertThat(fresh.path("flags")).isEmpty();
        assertThat(fresh.path("capturedAt").isNull()).isFalse();
        var old = upload(second, "AFTER", null, cameraPhoto(Duration.ofHours(3)), staff.token(), 201).path("data");
        assertThat(old.path("flags")).extracting(JsonNode::asText).containsExactly("CAPTURE_TIME_MISMATCH");

        // Flags never hold back the check-out; the work log shows them.
        assertThat(checkOut(second, staff.token(), 200).at("/data/status").asText()).isEqualTo("DONE");
        var log = fixtures.api("GET", path(second, "work-log"), null, admin.token(), 200);
        assertThat(log.path("otherPhotos").get(0).path("flags")).extracting(JsonNode::asText).containsExactly("CAPTURE_TIME_MISSING", "DUPLICATE_PHOTO");
        assertThat(log.path("otherPhotos")).hasSize(3);
    }

    // ---- checklist of planned work ----

    @Test
    void plansCopyTheirChecklistAndEveryWorkOrderNeedsItsChecklistToCheckOut() throws Exception {
        UUID machine = machine();
        var plan = fixtures.api("POST", "/api/v1/maintenance-plans", Map.of("machineId", machine, "title", "Vệ sinh tuần", "intervalDays", 7,
                "defaultAssigneeId", staff.id()), admin.token(), 201);
        String planPath = "/api/v1/maintenance-plans/" + plan.path("id").asText();
        fixtures.response("PUT", planPath + "/checklist", Map.of("items", List.of(Map.of("label", "x"))), staff.token(), 403);
        var withTemplate = fixtures.api("PUT", planPath + "/checklist", Map.of("items", List.of(Map.of("label", "Lau kính", "photoRequired", true),
                Map.of("label", "Kiểm tra cảm biến", "required", false))), admin.token(), 200);
        assertThat(withTemplate.path("checklist")).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE action = 'MAINTENANCE_PLAN_CHECKLIST_UPDATED' AND entity_id = ?", Long.class,
                UUID.fromString(plan.path("id").asText()))).isEqualTo(1);

        var order = fixtures.api("POST", planPath + "/generate-now", null, admin.token(), 201);
        assertThat(order.path("checklist")).hasSize(2);
        assertThat(order.at("/checklist/0/label").asText()).isEqualTo("Lau kính");
        assertThat(order.at("/checklist/0/photoRequired").asBoolean()).isTrue();
        assertThat(order.at("/checklist/1/required").asBoolean()).isFalse();
        // Changing the template later does not touch work orders already generated.
        fixtures.api("PUT", planPath + "/checklist", Map.of("items", List.of()), admin.token(), 200);
        assertThat(reload(order).path("checklist")).hasSize(2);

        // An accepted work order is unfinished: the plan makes no second one.
        fixtures.accept(order.path("id").asText(), staff.token());
        assertThat(code(fixtures.response("POST", planPath + "/generate-now", null, admin.token(), 409))).isEqualTo("PLAN_HAS_OPEN_WORK_ORDER");
        assertThat(fixtures.api("GET", planPath, null, admin.token(), 200).at("/currentWorkOrder/status").asText()).isEqualTo("ACCEPTED");
        fixtures.checkIn(order.path("id").asText(), staff.token(), 200);
        var missing = checkOut(order, staff.token(), 409);
        assertThat(code(missing)).isEqualTo("EVIDENCE_INCOMPLETE");
        assertThat(keys(missing.path("params"))).containsExactlyInAnyOrder("CHECKLIST_INCOMPLETE", "CHECKLIST_PHOTO_REQUIRED");
        assertThat(missing.at("/params/CHECKLIST_INCOMPLETE").asText()).contains("Lau kính").doesNotContain("Kiểm tra cảm biến");
        fixtures.api("POST", path(order, "checklist/" + order.at("/checklist/0/id").asText() + "/check"), Map.of("checked", true), staff.token(), 200);
        assertThat(keys(checkOut(order, staff.token(), 409).path("params"))).containsExactly("CHECKLIST_PHOTO_REQUIRED");
        upload(order, "CHECKLIST", order.at("/checklist/0/id").asText(), photo(), staff.token(), 201);
        assertThat(checkOut(order, staff.token(), 200).at("/data/status").asText()).isEqualTo("DONE");
        assertThat(jdbc.queryForObject("SELECT next_due_date > current_date + 5 AND last_completed_at IS NOT NULL FROM maintenance_plans WHERE id = ?", Boolean.class,
                UUID.fromString(plan.path("id").asText()))).isTrue();

        // Issue #170: a work order an Admin made by hand is held back by its checklist too.
        var manual = create("MAINTENANCE", machine, staff.id());
        checklist(manual, List.of(Map.of("label", "Kiểm tra servo", "photoRequired", true)));
        start(manual, staff.token());
        var held = checkOut(manual, staff.token(), 409);
        assertThat(code(held)).isEqualTo("EVIDENCE_INCOMPLETE");
        assertThat(held.path("fieldErrors").findValuesAsText("code")).containsExactly("CHECKLIST_INCOMPLETE", "CHECKLIST_PHOTO_REQUIRED");
        assertThat(held.at("/fieldErrors/0/params/items/0").asText()).isEqualTo("Kiểm tra servo");
    }
}
