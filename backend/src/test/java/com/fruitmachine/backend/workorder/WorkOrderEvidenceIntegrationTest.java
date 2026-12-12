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
import com.fruitmachine.backend.workorder.job.WorkOrderOverdueJob;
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
 * Issue #82: photo evidence, checklists, evidence rules on submit, Admin review (approve / reject), self-approval, flags, pending
 * reviews as unfinished work, plan checklist templates and the review reminder. The production minimums are set back here (the
 * test profile turns them off for suites about other behaviour); small limits keep the limit tests short.
 */
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {
    "app.work-order.evidence.at-machine-min=1",
    "app.work-order.evidence.before-min.RESTOCK=0", "app.work-order.evidence.before-min.MAINTENANCE=1", "app.work-order.evidence.before-min.INCIDENT=0",
    "app.work-order.evidence.after-min.RESTOCK=1", "app.work-order.evidence.after-min.MAINTENANCE=1", "app.work-order.evidence.after-min.INCIDENT=1",
    "app.work-order.evidence.max-attachments=7",
    "app.work-order.evidence.uploads-per-minute=9"
})
class WorkOrderEvidenceIntegrationTest extends AbstractOrderIntegrationTest {
    static final String BASE = "/api/v1/work-orders";
    static final AtomicInteger SIZE = new AtomicInteger(101);

    @Autowired MediaStorage mediaStorage;
    @Autowired SlidingWindowRateLimiter limiter;
    @Autowired WorkOrderOverdueJob overdueJob;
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

    JsonNode submit(JsonNode order, String token, int expected) throws Exception {
        return fixtures.response("POST", path(order, "complete"), Map.of("resultNote", "Đã xong"), token, expected);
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

    /** Everything a MAINTENANCE submission needs: the on-site photo, one BEFORE and one AFTER photo. */
    void fullEvidence(JsonNode order, String token) throws Exception {
        upload(order, "AT_MACHINE", token);
        upload(order, "BEFORE", token);
        upload(order, "AFTER", token);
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
        fixtures.api("POST", path(order, "start"), null, worker.token(), 200);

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
        assertThat(upload(order, "BEFORE", null, "not an image".getBytes(StandardCharsets.UTF_8), worker.token(), 400).path("fieldErrors").has("file")).isTrue();
        upload(order, null, null, photo(), worker.token(), 400);
        upload(order, "SELFIE", null, photo(), worker.token(), 400);
        upload(order, "CHECKLIST", null, photo(), worker.token(), 400);
        upload(order, "BEFORE", UUID.randomUUID().toString(), photo(), worker.token(), 400);
        upload(order, "CHECKLIST", UUID.randomUUID().toString(), photo(), worker.token(), 404);

        var list = fixtures.api("GET", path(order, "attachments"), null, worker.token(), 200).path("content");
        assertThat(list).hasSize(1);
        assertThat(fixtures.api("GET", path(order, "attachments"), null, admin.token(), 200).path("content")).hasSize(1);

        // Issue #107: the list convention.
        var page = fixtures.api("GET", path(order, "attachments"), null, worker.token(), 200);
        assertThat(page.path("page").asInt()).isZero();
        assertThat(page.path("size").asInt()).isEqualTo(20);
        assertThat(page.path("totalElements").asLong()).isEqualTo(1);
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
        assertThat(fixtures.api("GET", path(order, "attachments"), null, worker.token(), 200).path("content")).isEmpty();
        assertThat(jdbc.queryForObject("SELECT deleted_by FROM work_order_attachments WHERE id = ?", UUID.class, UUID.fromString(attachment))).isEqualTo(worker.id());
        assertThat(((InMemoryMediaStorage) mediaStorage).contains("private", (String) media.get("blob_name"))).isTrue();
        assertThat(events(order)).containsSubsequence("STARTED", "ATTACHMENT_ADDED", "ATTACHMENT_REMOVED");

        // Storage down: 503 and no row.
        ((InMemoryMediaStorage) mediaStorage).setAvailable(false);
        assertThat(upload(order, "BEFORE", null, photo(), worker.token(), 503).path("message").asText()).startsWith("MEDIA_STORAGE_UNAVAILABLE");
        ((InMemoryMediaStorage) mediaStorage).setAvailable(true);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_order_attachments WHERE work_order_id = ?", Long.class,
                UUID.fromString(order.path("id").asText()))).isEqualTo(1);
        // Signed URLs never reach the log.
        assertThat(output.getAll()).doesNotContain("sig=");
    }

    @Test
    void attachmentsAreLimitedPerWorkOrderAndUploadsPerMinute() throws Exception {
        var worker = fixtures.staff(admin.token(), PASSWORD);
        var order = create("INCIDENT", machine(), worker.id());
        fixtures.api("POST", path(order, "start"), null, worker.token(), 200);
        for (int i = 0; i < 7; i++) upload(order, "AFTER", worker.token());
        assertThat(code(upload(order, "AFTER", null, photo(), worker.token(), 409))).isEqualTo("EVIDENCE_LIMIT_REACHED");
        assertThat(code(upload(order, "AFTER", null, photo(), worker.token(), 409))).isEqualTo("EVIDENCE_LIMIT_REACHED");
        // 9 uploads in this minute: the 10th is refused with Retry-After.
        MvcResult limited = uploadCall(order, "AFTER", null, photo(), worker.token());
        assertThat(limited.getResponse().getStatus()).isEqualTo(429);
        assertThat(limited.getResponse().getHeader("Retry-After")).isNotBlank();
        clock.advance(Duration.ofMinutes(2));
        assertThat(code(upload(order, "AFTER", null, photo(), worker.token(), 409))).isEqualTo("EVIDENCE_LIMIT_REACHED");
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

        fixtures.api("POST", path(order, "start"), null, worker.token(), 200);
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
        assertThat(events(order)).containsSubsequence("UPDATED", "UPDATED", "STARTED", "CHECKLIST_CHECKED", "CHECKLIST_UNCHECKED");
    }

    // ---- submit rules ----

    @Test
    void submitListsEveryMissingItemUntilTheEvidenceIsComplete() throws Exception {
        var worker = fixtures.staff(admin.token(), PASSWORD);
        UUID machine = machine();
        var order = create("MAINTENANCE", machine, worker.id());
        var set = checklist(order, List.of(Map.of("label", "Vệ sinh khay A", "photoRequired", true), Map.of("label", "Kiểm tra servo"),
                Map.of("label", "Tùy chọn", "required", false)));
        String photoItem = set.at("/checklist/0/id").asText(), plainItem = set.at("/checklist/1/id").asText();
        UUID alert = raise(machine, AlertType.HARDWARE_FAULT);
        fixtures.api("POST", path(order, "alerts"), Map.of("alertId", alert), admin.token(), 200);
        fixtures.api("POST", path(order, "start"), null, worker.token(), 200);

        var everything = submit(order, worker.token(), 409);
        assertThat(code(everything)).isEqualTo("EVIDENCE_INCOMPLETE");
        assertThat(keys(everything.path("fieldErrors"))).containsExactlyInAnyOrder("AT_MACHINE_PHOTO_REQUIRED", "BEFORE_PHOTO_REQUIRED", "AFTER_PHOTO_REQUIRED",
                "CHECKLIST_INCOMPLETE", "CHECKLIST_PHOTO_REQUIRED");
        assertThat(everything.path("message").asText()).containsSubsequence("AT_MACHINE", "BEFORE", "AFTER", "checklist items not checked", "without their CHECKLIST photo");
        assertThat(everything.path("fieldErrors").path("CHECKLIST_INCOMPLETE").asText()).contains("Vệ sinh khay A", "Kiểm tra servo").doesNotContain("Tùy chọn");

        // An on-site photo from before the start of this attempt, or one the Admin uploaded, does not count.
        var early = upload(order, "AT_MACHINE", worker.token());
        jdbc.update("UPDATE work_order_attachments SET uploaded_at = uploaded_at - interval '1 hour' WHERE id = ?", UUID.fromString(early.path("id").asText()));
        upload(order, "AT_MACHINE", admin.token());
        upload(order, "BEFORE", worker.token());
        upload(order, "AFTER", worker.token());
        fixtures.api("POST", path(order, "checklist/" + photoItem + "/check"), Map.of("checked", true), worker.token(), 200);
        fixtures.api("POST", path(order, "checklist/" + plainItem + "/check"), Map.of("checked", true), worker.token(), 200);
        assertThat(keys(submit(order, worker.token(), 409).path("fieldErrors"))).containsExactlyInAnyOrder("AT_MACHINE_PHOTO_REQUIRED", "CHECKLIST_PHOTO_REQUIRED");

        upload(order, "AT_MACHINE", worker.token());
        upload(order, "CHECKLIST", photoItem, photo(), worker.token(), 201);
        // A removed photo does not count.
        var removed = upload(order, "AFTER", worker.token());
        assertThat(delete(order, removed.path("id").asText(), worker.token())).isEqualTo(204);

        var submitted = submit(order, worker.token(), 200).path("data");
        assertThat(submitted.path("status").asText()).isEqualTo("PENDING_REVIEW");
        assertThat(submitted.at("/checklist/0/photoCount").asLong()).isEqualTo(1);
        // Reviewers are told; nothing of the completion has happened yet.
        assertThat(notifications(admin.id(), order)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM alerts WHERE id = ?", String.class, alert)).isNotEqualTo("RESOLVED");
        assertThat(submitted.path("completedAt").isNull()).isTrue();
        // Nothing more to add while waiting for review.
        assertThat(code(upload(order, "AFTER", null, photo(), worker.token(), 409))).isEqualTo("WORK_ORDER_NOT_IN_PROGRESS");
        assertThat(code(fixtures.response("POST", path(order, "checklist/" + plainItem + "/check"), Map.of("checked", false), worker.token(), 409)))
                .isEqualTo("WORK_ORDER_NOT_IN_PROGRESS");
        assertThat(fixtures.api("GET", "/api/v1/work-orders?status=PENDING_REVIEW&machineId=" + machine, null, admin.token(), 200).path("content")).hasSize(1);
        assertThat(fixtures.api("GET", "/api/v1/dashboard/overview", null, admin.token(), 200).at("/workOrders/pendingReview").asLong()).isPositive();
    }

    @Test
    void theMinimumsDependOnTheType() throws Exception {
        UUID machine = machine();
        var restock = create("RESTOCK", machine, staff.id());
        var incident = create("INCIDENT", machine, staff.id());
        var maintenance = create("MAINTENANCE", machine, staff.id());
        fixtures.api("POST", path(incident, "start"), null, staff.token(), 200);
        assertThat(keys(submit(incident, staff.token(), 409).path("fieldErrors"))).containsExactlyInAnyOrder("AT_MACHINE_PHOTO_REQUIRED", "AFTER_PHOTO_REQUIRED");
        // The review view shows the same rules before the work starts (a RESTOCK work order needs restock lines to start).
        assertThat(keys(fixtures.api("GET", path(restock, "review"), null, admin.token(), 200).path("missingEvidence")))
                .containsExactly("AT_MACHINE_PHOTO_REQUIRED", "AFTER_PHOTO_REQUIRED");
        assertThat(keys(fixtures.api("GET", path(maintenance, "review"), null, admin.token(), 200).path("missingEvidence")))
                .containsExactly("AT_MACHINE_PHOTO_REQUIRED", "BEFORE_PHOTO_REQUIRED", "AFTER_PHOTO_REQUIRED");
        // RESTOCK work orders get no default checklist.
        assertThat(restock.path("checklist")).isEmpty();
    }

    // ---- review ----

    @Test
    void theAdminApprovesOrRejectsWithAReasonAndARejectionNeedsANewOnSitePhoto() throws Exception {
        var worker = fixtures.staff(admin.token(), PASSWORD);
        UUID machine = machine();
        var order = create("MAINTENANCE", machine, worker.id());
        UUID alert = raise(machine, AlertType.HIGH_TEMPERATURE);
        fixtures.api("POST", path(order, "alerts"), Map.of("alertId", alert), admin.token(), 200);
        fixtures.api("POST", path(order, "start"), null, worker.token(), 200);
        fullEvidence(order, worker.token());
        long version = submit(order, worker.token(), 200).at("/data/version").asLong();

        // Only reviewers decide; a reason is required to reject.
        fixtures.response("POST", path(order, "reject"), Map.of("version", version, "reason", "x"), worker.token(), 403);
        fixtures.response("POST", path(order, "approve"), Map.of("version", version), worker.token(), 403);
        fixtures.response("GET", path(order, "review"), null, worker.token(), 403);
        fixtures.response("POST", path(order, "reject"), Map.of("version", version, "reason", " "), admin.token(), 400);
        fixtures.response("POST", path(order, "reject"), Map.of("reason", "x"), admin.token(), 400);
        var rejected = fixtures.api("POST", path(order, "reject"), Map.of("version", version, "reason", "Ảnh tại máy không thấy mã máy"), admin.token(), 200);
        assertThat(rejected.path("status").asText()).isEqualTo("IN_PROGRESS");
        assertThat(rejected.path("rejectionCount").asInt()).isEqualTo(1);
        assertThat(rejected.path("reviewNote").asText()).isEqualTo("Ảnh tại máy không thấy mã máy");
        assertThat(rejected.path("reviewedBy").path("id").asText()).isEqualTo(admin.id().toString());
        assertThat(notifications(worker.id(), order)).isEqualTo(2);
        assertThat(code(fixtures.response("POST", path(order, "approve"), Map.of("version", rejected.path("version").asLong()), admin.token(), 409)))
                .isEqualTo("INVALID_WORK_ORDER_TRANSITION");

        // The old on-site photo belongs to the previous attempt.
        assertThat(keys(submit(order, worker.token(), 409).path("fieldErrors"))).containsExactlyInAnyOrder("AT_MACHINE_PHOTO_REQUIRED");
        upload(order, "AT_MACHINE", worker.token());
        long second = submit(order, worker.token(), 200).at("/data/version").asLong();
        var review = fixtures.api("GET", path(order, "review"), null, admin.token(), 200);
        assertThat(review.path("previousRejections")).hasSize(1);
        assertThat(review.at("/previousRejections/0/reason").asText()).isEqualTo("Ảnh tại máy không thấy mã máy");
        assertThat(review.at("/attachments/atMachine")).hasSize(2);
        assertThat(review.at("/attachments/before")).hasSize(1);
        assertThat(review.at("/attachments/after")).hasSize(1);
        assertThat(review.path("missingEvidence")).isEmpty();
        assertThat(review.at("/workOrder/status").asText()).isEqualTo("PENDING_REVIEW");
        assertThat(review.at("/workOrder/linkedAlerts/0/status").asText()).isEqualTo("OPEN");

        var done = fixtures.api("POST", path(order, "approve"), Map.of("version", second, "note", "Đạt"), admin.token(), 200);
        assertThat(done.path("status").asText()).isEqualTo("DONE");
        assertThat(done.path("completedBy").path("id").asText()).isEqualTo(worker.id().toString());
        assertThat(jdbc.queryForObject("SELECT status FROM alerts WHERE id = ?", String.class, alert)).isEqualTo("RESOLVED");
        assertThat(notifications(worker.id(), order)).isEqualTo(3);
        assertThat(events(order)).containsSubsequence("SUBMITTED", "REJECTED", "ATTACHMENT_ADDED", "SUBMITTED", "APPROVED");
    }

    @Test
    void anAdminWorkingTheirOwnWorkOrderIsApprovedAtOnce() throws Exception {
        var order = create("MAINTENANCE", machine(), admin.id());
        fixtures.api("POST", path(order, "start"), null, admin.token(), 200);
        assertThat(code(submit(order, admin.token(), 409))).isEqualTo("EVIDENCE_INCOMPLETE");
        fullEvidence(order, admin.token());
        var done = submit(order, admin.token(), 200);
        assertThat(done.path("message").asText()).isEqualTo("Work order completed");
        assertThat(done.at("/data/status").asText()).isEqualTo("DONE");
        assertThat(done.at("/data/reviewedBy/id").asText()).isEqualTo(admin.id().toString());
        // SUBMITTED and APPROVED are written in one transaction (same created_at).
        JsonNode approved = null;
        for (JsonNode event : fixtures.api("GET", path(order, "events") + "?size=100", null, admin.token(), 200).path("content")) if (event.path("type").asText().equals("APPROVED")) approved = event;
        assertThat(events(order)).contains("SUBMITTED", "APPROVED");
        assertThat(approved.at("/details/selfApproved").asBoolean()).isTrue();
        assertThat(approved.at("/actor/id").asText()).isEqualTo(admin.id().toString());
    }

    // ---- flags ----

    @Test
    void reusedPhotosAndMissingOrDistantCaptureTimesAreFlaggedButNeverBlock() throws Exception {
        UUID machine = machine();
        var first = create("INCIDENT", machine, staff.id());
        var second = create("INCIDENT", machine, staff.id());
        fixtures.api("POST", path(first, "start"), null, staff.token(), 200);
        fixtures.api("POST", path(second, "start"), null, staff.token(), 200);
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

        // Flags are for the reviewer only.
        assertThat(submit(second, staff.token(), 200).at("/data/status").asText()).isEqualTo("PENDING_REVIEW");
    }

    // ---- pending review is unfinished work; plans; reminder ----

    @Test
    void aPendingReviewKeepsThePlanBusyAndPlansCopyTheirChecklist() throws Exception {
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

        fixtures.api("POST", path(order, "start"), null, staff.token(), 200);
        fullEvidence(order, staff.token());
        upload(order, "CHECKLIST", order.at("/checklist/0/id").asText(), photo(), staff.token(), 201);
        fixtures.api("POST", path(order, "checklist/" + order.at("/checklist/0/id").asText() + "/check"), Map.of("checked", true), staff.token(), 200);
        var submitted = submit(order, staff.token(), 200).path("data");
        assertThat(submitted.path("status").asText()).isEqualTo("PENDING_REVIEW");
        assertThat(code(fixtures.response("POST", planPath + "/generate-now", null, admin.token(), 409))).isEqualTo("PLAN_HAS_OPEN_WORK_ORDER");
        assertThat(fixtures.api("GET", planPath, null, admin.token(), 200).at("/currentWorkOrder/status").asText()).isEqualTo("PENDING_REVIEW");

        // One reminder to the reviewers once the review waits more than 24 h.
        long before = notifications(admin.id(), order);
        overdueJob.remindReviews(clock.instant());
        assertThat(events(order)).doesNotContain("REVIEW_REMINDER");
        // Submitted 25 hours ago (the clock stays: the test's login tokens must not expire).
        jdbc.update("UPDATE work_orders SET submitted_at = submitted_at - interval '25 hours' WHERE id = ?", UUID.fromString(order.path("id").asText()));
        assertThat(overdueJob.remindReviews(clock.instant())).isEqualTo(1);
        assertThat(overdueJob.remindReviews(clock.instant())).isZero();
        assertThat(notifications(admin.id(), order)).isEqualTo(before + 1);
        assertThat(events(order)).contains("REVIEW_REMINDER");

        // A pending review can still be cancelled; the plan then skips the occurrence.
        var cancelled = fixtures.api("POST", path(order, "cancel"), Map.of("reason", "Máy thay mới", "version", reload(order).path("version").asLong()),
                admin.token(), 200);
        assertThat(cancelled.path("status").asText()).isEqualTo("CANCELLED");
    }

    @Test
    void theReviewShowsWhatTheMachineDidWhileTheWorkWasDone() throws Exception {
        var order = create("MAINTENANCE", machine(), staff.id());
        UUID machine = UUID.fromString(order.path("machineId").asText());
        UUID slot = fixtures.slot(machine, 6, admin.token());
        fixtures.api("POST", path(order, "start"), null, staff.token(), 200);
        jdbc.update("INSERT INTO maintenance_commands (command_code, machine_id, slot_id, operation, status, requested_by, idempotency_key, finished_at) "
                + "VALUES (?, ?, ?, 'OPEN_REFILL', 'COMPLETED', ?, ?, now())", "MC-ev" + UUID.randomUUID().toString().substring(0, 8), machine, slot, staff.id(),
                "ev-" + UUID.randomUUID().toString().substring(0, 12));
        jdbc.update("INSERT INTO machine_events (machine_id, event_type, source) VALUES (?, 'REFILL_GATE_OPENED', 'BACKEND')", machine);
        fullEvidence(order, staff.token());
        submit(order, staff.token(), 200);
        var review = fixtures.api("GET", path(order, "review"), null, admin.token(), 200);
        assertThat(review.at("/machineActivity/maintenanceCommands/0/operation").asText()).isEqualTo("OPEN_REFILL");
        assertThat(review.at("/machineActivity/maintenanceCommands/0/status").asText()).isEqualTo("COMPLETED");
        assertThat(review.at("/machineActivity/machineEvents").findValuesAsText("eventType")).contains("REFILL_GATE_OPENED");
        assertThat(review.at("/attachments/atMachine/0/url").asText()).contains("sig=");
    }
}
