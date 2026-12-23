package com.fruitmachine.backend.realtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.audit.service.AuditWriter;
import com.fruitmachine.backend.common.time.BusinessCalendar;
import com.fruitmachine.backend.maintenanceplan.service.MaintenancePlanGenerator;
import com.fruitmachine.backend.mqtt.BrokerAccounts;
import com.fruitmachine.backend.realtime.websocket.RealtimeSessions;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import com.fruitmachine.backend.support.TestDataFactory;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/** Issue #189: users, products, batches, maintenance plans, the audit log and the webhook log on the realtime channel. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.config.import=", "app.realtime.enabled=true",
        "app.realtime.allowed-origins=" + RealtimeClient.ORIGIN})
class RealtimeManagementIntegrationTest extends AbstractWebhookIntegrationTest {
    private static final String USER = "USER", PRODUCT = "PRODUCT", BATCH = "BATCH", PLAN = "MAINTENANCE_PLAN", AUDIT = "AUDIT_LOG", WEBHOOK_LOG = "WEBHOOK_LOG";
    private static final String PLANS = "/api/v1/maintenance-plans";

    @LocalServerPort int port;
    @Autowired RealtimeSessions sessions;
    @Autowired TransactionTemplate transactions;
    @Autowired AuditWriter auditWriter;
    @Autowired MaintenancePlanGenerator generator;
    @Autowired BusinessCalendar calendar;
    @MockitoBean BrokerAccounts broker;
    private final List<RealtimeClient> clients = new ArrayList<>();

    @AfterEach
    void disconnect() {
        clients.forEach(RealtimeClient::close);
        RealtimeClient.waitUntil(() -> sessions.count() == 0, Duration.ofSeconds(10), () -> sessions.count() + " connection(s) left");
    }

    private RealtimeClient keep(RealtimeClient client) {
        clients.add(client);
        return client;
    }

    private RealtimeClient connect(TestDataFactory.Account account) {
        return keep(RealtimeClient.ready(port, account.token()));
    }

    /** Everything that happened so far has been delivered and is forgotten. */
    private void settle() {
        RealtimeClient.pause(600);
        clients.forEach(client -> client.received.clear());
    }

    /** One message about this row, without anything but topic and id. */
    private void one(RealtimeClient client, String topic, Object id) {
        JsonNode message = client.awaitChange(topic, id);
        var fields = new ArrayList<String>();
        message.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactly("type", "eventId", "topic", "id", "at");
        RealtimeClient.pause(600);
        assertThat(client.changes(topic)).isEqualTo(1);
    }

    private void none(RealtimeClient client, String topic) {
        RealtimeClient.pause(600);
        assertThat(client.changes(topic)).isZero();
    }

    private JsonNode get(String path) throws Exception {
        return fixtures.api("GET", path, null, admin.token(), 200);
    }

    // ---- users ----

    @Test
    void usersAreAnnouncedToThoseWhoMayReadThem() throws Exception {
        RealtimeClient manager = connect(admin), worker = connect(staff);
        settle();
        String email = UUID.randomUUID() + "@example.invalid";
        var body = Map.of("email", email, "password", PASSWORD, "fullName", "Nhân viên mới");
        UUID user = TestDataFactory.id(fixtures.api("POST", "/api/v1/users", body, admin.token(), 201));
        one(manager, USER, user);
        assertThat(manager.received.toString()).doesNotContain(email, "Nhân viên");
        settle();
        fixtures.response("POST", "/api/v1/users", body, admin.token(), 409);
        none(manager, USER);

        String path = "/api/v1/users/" + user;
        fixtures.api("PUT", path, Map.of("fullName", "Tên khác"), admin.token(), 200);
        manager.awaitChange(USER, user);
        assertThat(get(path).path("fullName").asText()).isEqualTo("Tên khác");
        one(manager, USER, user);
        settle();
        fixtures.api("PATCH", path + "/status", Map.of("status", "INACTIVE"), admin.token(), 200);
        one(manager, USER, user);
        settle();
        fixtures.response("PATCH", "/api/v1/users/" + admin.id() + "/status", Map.of("status", "LOCKED"), admin.token(), 409);
        none(manager, USER);
        assertThat(worker.received).allMatch(m -> !m.path("topic").asText().equals(USER));
    }

    // ---- products and batches ----

    @Test
    void productsReachAdminAndStaffAndStillTheCatalogOfEveryKiosk() throws Exception {
        Shop shop = shop(1);
        RealtimeClient manager = connect(admin), worker = connect(staff), kiosk = keep(RealtimeClient.readyKiosk(port, shop.key()));
        settle();
        UUID product = fixtures.product(admin.token());
        one(manager, PRODUCT, product);
        assertThat(worker.changes(PRODUCT)).isEqualTo(1);
        assertThat(kiosk.received).isEmpty();
        settle();

        String path = "/api/v1/products/" + product;
        long version = get(path).path("version").asLong();
        fixtures.api("PUT", path, Map.of("name", "Tô khác", "price", "36000", "version", version), admin.token(), 200);
        manager.awaitChange(PRODUCT, product);
        assertThat(get(path).path("name").asText()).isEqualTo("Tô khác");
        one(manager, PRODUCT, product);
        assertThat(worker.changes(PRODUCT)).isEqualTo(1);
        kiosk.awaitChange("CATALOG", null);
        settle();

        fixtures.response("PUT", path, Map.of("name", "Tô cũ", "price", "36000", "version", version), admin.token(), 409);
        fixtures.response("PUT", path, Map.of("name", "", "price", "-1"), admin.token(), 400);
        fixtures.response("DELETE", path + "/image", null, admin.token(), 200);
        none(manager, PRODUCT);
        assertThat(kiosk.received).isEmpty();

        fixtures.api("PATCH", path + "/status", Map.of("status", "INACTIVE"), admin.token(), 200);
        one(manager, PRODUCT, product);
        settle();
        assertThat(mvc.perform(multipart(HttpMethod.PUT, path + "/image").file(new MockMultipartFile("file", "p.jpg", "image/jpeg", TestDataFactory.photo()))
                .header("Authorization", "Bearer " + admin.token())).andReturn().getResponse().getStatus()).isEqualTo(200);
        one(manager, PRODUCT, product);
        settle();
        fixtures.response("DELETE", path + "/image", null, admin.token(), 200);
        one(manager, PRODUCT, product);
        assertThat(kiosk.received).allMatch(m -> m.path("topic").asText().equals("CATALOG"));
    }

    @Test
    void batchesReachAdminAndStaffAndABlockStillTheStock() throws Exception {
        UUID product = fixtures.product(admin.token());
        RealtimeClient manager = connect(admin), worker = connect(staff);
        settle();
        UUID batch = fixtures.batch(product, 3, admin.token());
        one(manager, BATCH, batch);
        assertThat(worker.changes(BATCH)).isEqualTo(1);
        assertThat(manager.changes("INVENTORY")).isZero();
        settle();
        jdbc.update("UPDATE product_batches SET sale_blocked = TRUE, sale_blocked_at = now(), sale_block_reason = 'x', version = version + 1 WHERE id = ?", batch);
        String unblock = "/api/v1/product-batches/" + batch + "/unblock-sale";
        fixtures.api("POST", unblock, Map.of("note", "Lô ổn"), admin.token(), 200);
        one(manager, BATCH, batch);
        manager.awaitChange("INVENTORY", null);
        settle();
        fixtures.response("POST", unblock, Map.of("note", "Lô ổn"), admin.token(), 409);
        none(manager, BATCH);
    }

    // ---- maintenance plans ----

    private LocalDate today() {
        return calendar.today(clock.instant());
    }

    private JsonNode plan(UUID machine, LocalDate first) throws Exception {
        return fixtures.api("POST", PLANS, Map.of("machineId", machine, "title", "Vệ sinh khoang lạnh", "intervalDays", 7, "leadDays", 0,
                "firstDueDate", first.toString(), "defaultAssigneeId", staff.id()), admin.token(), 201);
    }

    @Test
    void everyChangeOfAPlanIsAnnounced() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        RealtimeClient manager = connect(admin), worker = connect(staff);
        settle();
        UUID plan = TestDataFactory.id(plan(machine, today().plusDays(5)));
        one(manager, PLAN, plan);
        settle();
        String path = PLANS + "/" + plan;
        long version = get(path).path("version").asLong();
        fixtures.api("PATCH", path, Map.of("version", version, "title", "Tên khác"), admin.token(), 200);
        one(manager, PLAN, plan);
        settle();
        fixtures.response("PATCH", path, Map.of("version", version, "title", "Cũ"), admin.token(), 409);
        fixtures.response("PATCH", path, Map.of("version", version + 1, "nextDueDate", today().minusDays(1).toString()), admin.token(), 400);
        fixtures.api("POST", path + "/activate", null, admin.token(), 200);
        none(manager, PLAN);

        fixtures.api("POST", path + "/deactivate", null, admin.token(), 200);
        one(manager, PLAN, plan);
        fixtures.api("POST", path + "/activate", null, admin.token(), 200);
        settle();
        fixtures.api("PUT", path + "/checklist", Map.of("items", List.of(Map.of("label", "Lau khay"))), admin.token(), 200);
        one(manager, PLAN, plan);
        settle();
        fixtures.api("PUT", path + "/tasks", Map.of("tasks", List.of()), admin.token(), 200);
        one(manager, PLAN, plan);
        settle();
        fixtures.api("POST", path + "/generate-now", null, admin.token(), 201);
        one(manager, PLAN, plan);
        // Staff may read every plan.
        assertThat(worker.changes(PLAN)).isEqualTo(1);
    }

    @Test
    void aFinishedOrCancelledWorkOrderMovesItsPlan() throws Exception {
        JsonNode done = plan(fixtures.machine(admin.token()), today()), cancelled = plan(fixtures.machine(admin.token()), today());
        UUID order = TestDataFactory.id(done.path("generatedWorkOrder")), other = TestDataFactory.id(cancelled.path("generatedWorkOrder"));
        fixtures.startWork(order, staff.token());
        RealtimeClient manager = connect(admin);
        settle();
        fixtures.finishWork(order, "Đã vệ sinh", staff.token());
        manager.awaitChange(PLAN, done.path("id").asText());
        assertThat(get(PLANS + "/" + done.path("id").asText()).path("nextDueDate").asText()).isEqualTo(today().plusDays(7).toString());
        settle();
        long version = get("/api/v1/work-orders/" + other).path("version").asLong();
        fixtures.api("POST", "/api/v1/work-orders/" + other + "/cancel", Map.of("reason", "Không cần nữa", "version", version), admin.token(), 200);
        manager.awaitChange(PLAN, cancelled.path("id").asText());
        assertThat(get(PLANS + "/" + cancelled.path("id").asText()).path("lastGenerationNote").asText()).isEqualTo("OCCURRENCE_CANCELLED");
    }

    @Test
    void theSchedulerAnnouncesARefusalOnce() throws Exception {
        UUID machine = fixtures.machine(admin.token()), plan = TestDataFactory.id(plan(machine, today().plusDays(1)));
        jdbc.update("UPDATE maintenance_plans SET next_due_date = ? WHERE id = ?", today(), plan);
        jdbc.update("UPDATE machines SET status = 'INACTIVE' WHERE id = ?", machine);
        RealtimeClient manager = connect(admin);
        settle();
        generator.generateIfDue(plan, today());
        one(manager, PLAN, plan);
        settle();
        generator.generateIfDue(plan, today());
        none(manager, PLAN);
        jdbc.update("UPDATE machines SET status = 'ACTIVE' WHERE id = ?", machine);
        assertThat(generator.generateIfDue(plan, today()).result()).isEqualTo(MaintenancePlanGenerator.Result.CREATED);
        one(manager, PLAN, plan);
    }

    // ---- audit log ----

    private long audits(String action, UUID entity) {
        return count("SELECT count(*) FROM audit_logs WHERE action = ? AND entity_id = ?", action, entity);
    }

    /** The first message of the 5 s may already be used. */
    private void awaitTopicOnly(RealtimeClient client, String topic) {
        RealtimeClient.waitUntil(() -> client.changes(topic) > 0, Duration.ofSeconds(7), () -> "no " + topic + ": " + client.received);
        assertThat(client.received.stream().filter(m -> m.path("topic").asText().equals(topic))).allMatch(m -> !m.has("id") && !m.has("machineId"));
    }

    /** A new connection, so that its first message is not held back. */
    private RealtimeClient quiet(TestDataFactory.Account account) {
        RealtimeClient.pause(600);
        return connect(account);
    }

    @Test
    void anAuditRowWithoutATransactionOfItsCallerIsSavedAndAnnounced() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        when(broker.usable(any())).thenReturn(true);
        when(broker.create(any(), any())).thenReturn(true);
        when(broker.setPassword(any(), any())).thenReturn(true);
        RealtimeClient manager = quiet(admin), worker = connect(staff);
        String path = "/api/v1/machines/" + machine + "/mqtt-account";
        fixtures.response("POST", path, Map.of(), admin.token(), 201);
        manager.awaitChange(AUDIT, null);
        assertThat(audits("MACHINE_MQTT_ACCOUNT_CREATED", machine)).isEqualTo(1);
        settle();
        fixtures.response("POST", path + "/reset-password", Map.of(), admin.token(), 200);
        awaitTopicOnly(manager, AUDIT);
        assertThat(audits("MACHINE_MQTT_PASSWORD_RESET", machine)).isEqualTo(1);
        assertThat(worker.received).noneMatch(m -> m.path("topic").asText().equals(AUDIT));
    }

    @Test
    void aFailedLoginIsAnnounced() throws Exception {
        String email = jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, staff.id());
        RealtimeClient manager = quiet(admin);
        fixtures.response("POST", "/api/v1/auth/login", Map.of("email", email, "password", "Wrong-passphrase-123"), null, 401);
        manager.awaitChange(AUDIT, null);
        assertThat(audits("LOGIN_FAILED", staff.id())).isEqualTo(1);
    }

    @Test
    void anAuditRowRolledBackIsNotAnnounced() {
        RealtimeClient manager = quiet(admin);
        UUID entity = UUID.randomUUID();
        transactions.executeWithoutResult(status -> {
            auditWriter.writeSystem("LOGIN", "USER", entity, null, null);
            status.setRollbackOnly();
        });
        none(manager, AUDIT);
        assertThat(audits("LOGIN", entity)).isZero();
    }

    @Test
    void manyAuditRowsBecomeFewMessagesAndTheLastIsTold() {
        RealtimeClient manager = quiet(admin);
        Instant last = null;
        for (int i = 0; i < 100; i++) {
            last = Instant.now();
            auditWriter.writeSystem("LOGIN", "USER", UUID.randomUUID(), null, null);
            if (i == 0) manager.awaitChange(AUDIT, null);
            RealtimeClient.pause(15);
        }
        fewMessages(manager, AUDIT, last);
    }

    private void fewMessages(RealtimeClient client, String topic, Instant last) {
        assertThat(client.changes(topic)).isEqualTo(1);
        RealtimeClient.waitUntil(() -> client.changes(topic) == 2, Duration.ofSeconds(7), () -> "received " + client.received);
        RealtimeClient.pause(1000);
        var messages = client.received.stream().filter(m -> m.path("topic").asText().equals(topic)).toList();
        assertThat(messages).hasSize(2);
        assertThat(Instant.parse(messages.getLast().path("at").asText())).isAfterOrEqualTo(last.minusMillis(5));
    }

    // ---- webhook log ----

    @Test
    void validDuplicateAndRejectedWebhooksAreAnnouncedWithoutId() throws Exception {
        PlacedOrder order = placeOrder(shop(2));
        pay(order, 201);
        String reference = referenceOf(order.orderId()), amount = orderTotal(order.orderId());
        RealtimeClient first = quiet(admin), worker = connect(staff);
        assertThat(paid(reference, "TXN-" + order.orderId(), amount)).isEqualTo(200);
        first.awaitChange(WEBHOOK_LOG, null);
        RealtimeClient second = quiet(admin);
        assertThat(paid(reference, "TXN-" + order.orderId(), amount)).isEqualTo(200);
        second.awaitChange(WEBHOOK_LOG, null);
        RealtimeClient third = quiet(admin);
        String forged = webhookBody(reference, "TXN-FORGED", amount, "SUCCESS");
        assertThat(webhook(WEBHOOK, forged, "0".repeat(64)).getResponse().getStatus()).isGreaterThanOrEqualTo(400);
        third.awaitChange(WEBHOOK_LOG, null);
        assertThat(worker.received).noneMatch(m -> m.path("topic").asText().equals(WEBHOOK_LOG));
        assertThat(third.received.toString()).doesNotContain(reference);
    }

    @Test
    void aFloodOfInvalidWebhooksBecomesFewMessages() throws Exception {
        RealtimeClient manager = quiet(admin);
        Instant last = null;
        for (int i = 0; i < 100; i++) {
            last = Instant.now();
            webhook(WEBHOOK, "{\"n\":" + i + "}", "0".repeat(64));
            if (i == 0) manager.awaitChange(WEBHOOK_LOG, null);
        }
        fewMessages(manager, WEBHOOK_LOG, last);
    }
}
