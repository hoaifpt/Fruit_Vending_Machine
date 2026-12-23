package com.fruitmachine.backend.realtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.auth.mail.PasswordMailEvent;
import com.fruitmachine.backend.dispense.service.DispenseService;
import com.fruitmachine.backend.dispense.service.MachineCommandGateway;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.realtime.websocket.RealtimeSessions;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import com.fruitmachine.backend.support.TestDataFactory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/** Issue #183: the realtime channel over a real port, driven by the real business flows. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.config.import=", "app.realtime.enabled=true",
        "app.realtime.allowed-origins=https://web.test.invalid," + RealtimeClient.ORIGIN})
@Import(RealtimeIntegrationTest.Extras.class)
@ExtendWith(OutputCaptureExtension.class)
@RecordApplicationEvents
class RealtimeIntegrationTest extends AbstractWebhookIntegrationTest {
    private static final String NEW_PASSWORD = "Another-test-passphrase-1";

    @LocalServerPort int port;
    @Autowired DispenseService dispense;
    @Autowired RealtimeSessions sessions;
    @Autowired TransactionTemplate transactions;
    @Autowired ApplicationEventPublisher publisher;
    @Autowired ApplicationContext context;
    @Autowired ApplicationEvents published;
    private final List<RealtimeClient> clients = new ArrayList<>();

    @AfterEach
    void disconnect() {
        clients.forEach(RealtimeClient::close);
        RealtimeClient.waitUntil(() -> sessions.count() == 0, Duration.ofSeconds(10), () -> sessions.count() + " connection(s) left");
    }

    private RealtimeClient connect(TestDataFactory.Account account) {
        return keep(RealtimeClient.ready(port, account.token()));
    }

    private RealtimeClient anonymous() {
        return keep(RealtimeClient.open(port));
    }

    private RealtimeClient keep(RealtimeClient client) {
        clients.add(client);
        return client;
    }

    // ---- 1. handshake and authentication ----

    @Test
    void theHandshakeNeedsNoTokenButAKnownOriginAndNothingIsSentBeforeAuth() throws Exception {
        assertThat(RealtimeClient.refusedStatus(port, "https://evil.test.invalid")).isEqualTo(403);
        RealtimeClient client = anonymous();
        placeOrder();
        assertThat(client.closeCode()).isEqualTo(4401);
        assertThat(client.received).isEmpty();
    }

    @Test
    void anythingButAValidAuthFirstEndsTheConnection() throws Exception {
        assertThat(anonymous().send("hello").closeCode()).isEqualTo(4401);
        assertThat(anonymous().send("{\"type\":\"SUBSCRIBE\"}").closeCode()).isEqualTo(4401);
        assertThat(anonymous().send("{\"type\":\"AUTH\"}").closeCode()).isEqualTo(4401);
        assertThat(anonymous().auth("not.a.token").closeCode()).isEqualTo(4401);
        assertThat(anonymous().send("x".repeat(9000)).closeCode()).isEqualTo(1009);

        String old = staff.token();
        jdbc.update("UPDATE users SET password_changed_at = date_trunc('second', now()) + interval '5 seconds' WHERE id = ?", staff.id());
        assertThat(anonymous().auth(old).closeCode()).isEqualTo(4401);
        jdbc.update("UPDATE users SET password_changed_at = NULL, status = 'LOCKED' WHERE id = ?", staff.id());
        assertThat(anonymous().auth(old).closeCode()).isEqualTo(4401);
        jdbc.update("UPDATE users SET status = 'ACTIVE', must_change_password = TRUE WHERE id = ?", staff.id());
        assertThat(anonymous().auth(old).closeCode()).isEqualTo(4403);
    }

    @Test
    void anExpiredTokenEndsTheConnectionUnlessTheClientSentANewOne() throws Exception {
        String email = jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, staff.id());
        var session = fixtures.api("POST", "/api/v1/auth/login", Map.of("email", email, "password", PASSWORD), null, 200);
        String token = session.path("accessToken").asText();
        RealtimeClient renewed = keep(RealtimeClient.ready(port, token)), forgotten = keep(RealtimeClient.ready(port, token));
        assertThat(renewed.received.getFirst()).isEqualTo(json.readTree("{\"type\":\"READY\",\"heartbeatSeconds\":25}"));
        clock.advance(Duration.ofMinutes(10));
        // The same session: signing in again would end both connections (issue #202).
        renewed.auth(fixtures.api("POST", "/api/v1/auth/refresh", Map.of("refreshToken", session.path("refreshToken").asText()), null, 200).path("accessToken").asText());
        RealtimeClient.waitUntil(() -> renewed.received.size() == 2, Duration.ofSeconds(2), () -> "no second READY");
        clock.advance(Duration.ofMinutes(8));
        assertThat(forgotten.closeCode()).isEqualTo(4401);
        assertThat(anonymous().auth(token).closeCode()).isEqualTo(4401);
        assertThat(renewed.isOpen()).isTrue();
        clock.reset();
    }

    @Test
    void aSecondAuthMustBeOfTheSameUserAndUnknownMessagesAreIgnored() {
        RealtimeClient client = connect(admin);
        client.send("{\"type\":\"SOMETHING_NEW\"}").auth(admin.token());
        RealtimeClient.waitUntil(() -> client.received.size() == 2, Duration.ofSeconds(2), () -> "no second READY");
        assertThat(client.isOpen()).isTrue();
        assertThat(client.auth(staff.token()).closeCode()).isEqualTo(4401);
        RealtimeClient bad = connect(admin);
        assertThat(bad.auth("not.a.token").closeCode()).isEqualTo(4401);
    }

    // ---- 2. ended sessions ----

    @Test
    void lockingAnAccountEndsOnlyItsConnections() throws Exception {
        RealtimeClient first = connect(staff), second = connect(staff), other = connect(admin);
        fixtures.api("PATCH", "/api/v1/users/" + staff.id() + "/status", Map.of("status", "LOCKED"), admin.token(), 200);
        assertThat(first.closeCode()).isEqualTo(4401);
        assertThat(second.closeCode()).isEqualTo(4401);
        assertThat(other.isOpen()).isTrue();
    }

    @Test
    void changingOrResettingThePasswordEndsTheConnections() throws Exception {
        RealtimeClient other = connect(admin);
        RealtimeClient changed = connect(staff);
        fixtures.response("POST", "/api/v1/auth/change-password", Map.of("currentPassword", PASSWORD, "newPassword", NEW_PASSWORD, "confirmNewPassword", NEW_PASSWORD),
                staff.token(), 200);
        assertThat(changed.closeCode()).isEqualTo(4401);

        var forgetful = fixtures.staff(admin.token(), PASSWORD);
        RealtimeClient reset = connect(forgetful);
        fixtures.response("POST", "/api/v1/auth/forgot-password",
                Map.of("email", jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, forgetful.id())), null, 202);
        String link = published.stream(PasswordMailEvent.class).filter(e -> e.kind() == PasswordMailEvent.Kind.RESET_LINK && e.userId().equals(forgetful.id()))
                .findFirst().orElseThrow().token();
        assertThat(reset.isOpen()).isTrue();
        fixtures.response("POST", "/api/v1/auth/reset-password", Map.of("token", link, "newPassword", NEW_PASSWORD, "confirmNewPassword", NEW_PASSWORD), null, 204);
        assertThat(reset.closeCode()).isEqualTo(4401);

        var helped = fixtures.staff(admin.token(), PASSWORD);
        RealtimeClient byAdmin = connect(helped);
        fixtures.response("POST", "/api/v1/users/" + helped.id() + "/reset-password", Map.of("method", "TEMPORARY"), admin.token(), 200);
        assertThat(byAdmin.closeCode()).isEqualTo(4401);
        assertThat(other.isOpen()).isTrue();
    }

    // ---- 3. topics ----

    @Test
    void anOrderIsAnnouncedAfterItsCommitWithoutBusinessData() throws Exception {
        RealtimeClient client = connect(admin);
        PlacedOrder order = placeOrder();
        JsonNode message = client.awaitChange("ORDER", order.orderId());
        assertThat(fixtures.api("GET", "/api/v1/orders/" + order.orderId(), null, admin.token(), 200).path("status").asText()).isEqualTo("PENDING_PAYMENT");
        var fields = new ArrayList<String>();
        message.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactly("type", "eventId", "topic", "id", "machineId", "at");
        assertThat(message.path("type").asText()).isEqualTo("CHANGED");
        assertThat(message.path("machineId").asText()).isEqualTo(order.shop().machineId().toString());
        UUID.fromString(message.path("eventId").asText());
        java.time.Instant.parse(message.path("at").asText());
    }

    @Test
    void aRollbackAnnouncesNothing() {
        RealtimeClient client = connect(admin);
        UUID never = UUID.randomUUID(), sentinel = UUID.randomUUID();
        transactions.executeWithoutResult(status -> {
            publisher.publishEvent(DataChangedEvent.of(RealtimeTopic.ORDER, never, null));
            status.setRollbackOnly();
        });
        change(RealtimeTopic.ORDER, sentinel, 1);
        client.awaitChange("ORDER", sentinel);
        assertThat(client.received).noneMatch(RealtimeClient.change("ORDER", never));
    }

    @Test
    void cancelledAndExpiredOrdersAreAnnouncedWithTheirPayments() throws Exception {
        PlacedOrder cancelled = placeOrder(), expired = placeOrder();
        pay(cancelled, 201);
        pay(expired, 201);
        RealtimeClient.pause(500);
        RealtimeClient client = connect(admin);
        kioskCall("POST", cancelled.order() + "/cancel", cancelled.shop().key(), null);
        assertThat(orderStatus(cancelled.orderId())).isEqualTo("CANCELLED");
        client.awaitChange("ORDER", cancelled.orderId());
        client.awaitChange("PAYMENT", paymentId(referenceOf(cancelled.orderId())));

        clock.advance(Duration.ofMinutes(6));
        assertThat(expiry.sweep()).isEqualTo(1);
        client.awaitChange("ORDER", expired.orderId());
        client.awaitChange("PAYMENT", paymentId(referenceOf(expired.orderId())));

        // Money for the cancelled order: a refund candidate, the order itself is unchanged.
        long orders = client.changes("ORDER");
        String reference = referenceOf(cancelled.orderId());
        paid(reference, "TXN-LATE-" + cancelled.orderId(), orderTotal(cancelled.orderId()));
        client.awaitChange("REFUND", cancelled.orderId());
        assertThat(client.changes("ORDER")).isEqualTo(orders);
    }

    @Test
    void theLifeOfAFailedOrderReachesEveryTopicAndStaffHearsNoneOfThem() throws Exception {
        PlacedOrder order = placeOrder();
        pay(order, 201);
        UUID payment = paymentId(referenceOf(order.orderId()));
        RealtimeClient.pause(500);
        RealtimeClient client = connect(admin), worker = connect(staff);

        assertThat(paid(referenceOf(order.orderId()), "TXN-" + order.orderId(), orderTotal(order.orderId()))).isEqualTo(200);
        client.awaitChange("PAYMENT", payment);
        client.awaitChange("ORDER", order.orderId());
        assertThat(client.changes("REFUND")).isZero();
        RealtimeClient.pause(500);
        client.received.clear();

        String machine = jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, order.shop().machineId());
        String command = jdbc.queryForObject("SELECT command_code FROM dispense_commands WHERE order_id = ?", String.class, order.orderId());
        dispense.handleMachineEvent(machine, DispenseService.EVENT_ABORTED, command);
        client.awaitChange("ORDER", order.orderId());
        client.awaitChange("REFUND", order.orderId());
        UUID alert = jdbc.queryForObject("SELECT id FROM alerts WHERE machine_id = ? AND type = 'DISPENSE_FAILED'", UUID.class, order.shop().machineId());
        client.awaitChange("ALERT", alert);
        client.awaitChange("NOTIFICATION", null);
        RealtimeClient.pause(500);
        client.received.clear();

        fixtures.api("POST", "/api/v1/payments/" + payment + "/refund", Map.of("reason", "DISPENSE_FAILED", "transferReference", "FT-RT-1"), admin.token(), 200);
        client.awaitChange("PAYMENT", payment);
        client.awaitChange("ORDER", order.orderId());
        client.awaitChange("REFUND", order.orderId());
        client.received.clear();

        fixtures.api("POST", "/api/v1/alerts/" + alert + "/acknowledge", null, admin.token(), 200);
        client.awaitChange("ALERT", alert);
        RealtimeClient.pause(500);
        client.received.clear();
        fixtures.api("POST", "/api/v1/alerts/" + alert + "/resolve", Map.of(), admin.token(), 200);
        client.awaitChange("ALERT", alert);

        assertThat(worker.received).noneMatch(m -> Set.of("ORDER", "PAYMENT", "REFUND", "ALERT").contains(m.path("topic").asText()));
        assertThat(worker.isOpen()).isTrue();
    }

    @Test
    void aDuplicatePaymentEntersTheRefundListWhenTheOrderIsServed() throws Exception {
        PlacedOrder order = placeOrder();
        pay(order, 201);
        String first = referenceOf(order.orderId()), second = insertPendingAttempt(order.orderId(), "RT-DUP-" + order.orderId(), orderTotal(order.orderId()));
        paid(first, "TXN-A-" + order.orderId(), orderTotal(order.orderId()));
        paid(second, "TXN-B-" + order.orderId(), orderTotal(order.orderId()));
        RealtimeClient.pause(500);
        RealtimeClient client = connect(admin);
        String machine = jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, order.shop().machineId());
        String command = jdbc.queryForObject("SELECT command_code FROM dispense_commands WHERE order_id = ?", String.class, order.orderId());
        dispense.handleMachineEvent(machine, DispenseService.EVENT_COMPLETED, command);
        client.awaitChange("ORDER", order.orderId());
        client.awaitChange("REFUND", order.orderId());
    }

    @Test
    void aNotificationReachesOnlyItsReceiversAndReadingItTheirOtherTabs() throws Exception {
        UUID notification = jdbc.queryForObject("INSERT INTO notifications (user_id, title, message, severity, type) VALUES (?, 'T', 'M', 'INFO', 'SYSTEM') RETURNING id",
                UUID.class, staff.id());
        RealtimeClient tab = connect(staff), otherTab = connect(staff), other = connect(admin);
        fixtures.api("POST", "/api/v1/notifications/" + notification + "/read", null, staff.token(), 200);
        JsonNode message = tab.awaitChange("NOTIFICATION", notification);
        otherTab.awaitChange("NOTIFICATION", notification);
        assertThat(message.has("machineId")).isFalse();
        // Reading it again changes nothing.
        fixtures.api("POST", "/api/v1/notifications/" + notification + "/read", null, staff.token(), 200);
        RealtimeClient.pause(600);
        assertThat(tab.changes("NOTIFICATION")).isEqualTo(1);
        assertThat(other.changes("NOTIFICATION")).isZero();
    }

    // ---- 4. delivery ----

    @Test
    void repeatsWithinTheWindowBecomeOneMessage() {
        RealtimeClient client = connect(admin);
        UUID order = UUID.randomUUID();
        change(RealtimeTopic.ORDER, order, 5);
        client.awaitChange("ORDER", order);
        RealtimeClient.pause(600);
        assertThat(client.received.stream().filter(RealtimeClient.change("ORDER", order))).hasSize(1);
    }

    @Test
    void aClientThatStopsReadingDelaysNobodyAndIsClosed() throws Exception {
        Shop shop = shop(3);
        RealtimeClient healthy = connect(admin);
        try (var slow = new SilentClient(port, staff.token())) {
            RealtimeClient.waitUntil(() -> sessions.count() == 2, Duration.ofSeconds(2), () -> "not connected");
            // About 9 MB for the slow user only: more than its socket buffers hold.
            for (int round = 0; round < 6; round++) {
                transactions.executeWithoutResult(status -> {
                    for (int i = 0; i < 9000; i++) publisher.publishEvent(DataChangedEvent.notification(UUID.randomUUID(), Set.of(staff.id())));
                });
                RealtimeClient.pause(350);
            }
            long start = System.nanoTime();
            PlacedOrder order = placeOrder(shop);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
            healthy.awaitChange("ORDER", order.orderId());
            RealtimeClient.waitUntil(() -> sessions.count() == 1, Duration.ofSeconds(15), () -> "the slow connection is still open");
        }
        assertThat(healthy.isOpen()).isTrue();
    }

    // ---- 5. limits ----

    @Test
    void aUserHasTenConnectionsAndAnAddressTenUnauthenticatedOnes() {
        for (int i = 0; i < 10; i++) connect(staff);
        assertThat(anonymous().auth(staff.token()).closeCode()).isEqualTo(4429);
        connect(admin);
        for (int i = 0; i < 10; i++) anonymous();
        assertThat(anonymous().closeCode()).isEqualTo(4429);
    }

    // ---- 6. the rest of the application ----

    @Test
    void theSharedSchedulerOfTheJobsIsStillThere() {
        assertThat(context.getBeansOfType(TaskScheduler.class)).containsOnlyKeys("taskScheduler");
        assertThat(context.getBeanProvider(TaskScheduler.class).getIfAvailable()).isNotNull();
        int before = Extras.TICKS.get();
        RealtimeClient.waitUntil(() -> Extras.TICKS.get() > before + 2, Duration.ofSeconds(5), () -> "scheduled job stopped");
    }

    @Test
    void noTokenIsLogged(CapturedOutput output) {
        RealtimeClient client = connect(admin);
        client.auth(admin.token() + "x");
        assertThat(client.closeCode()).isEqualTo(4401);
        assertThat(output.getAll()).doesNotContain(admin.token()).doesNotContain("accessToken");
    }

    private void change(RealtimeTopic topic, UUID id, int times) {
        for (int i = 0; i < times; i++)
            transactions.executeWithoutResult(status -> publisher.publishEvent(DataChangedEvent.of(topic, id, null)));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Extras {
        static final AtomicInteger TICKS = new AtomicInteger();

        @Bean
        @Primary
        MachineCommandGateway connectedCommandGateway() {
            return (machineCode, commandCode, columnCode) -> true;
        }

        @Bean
        Ticker ticker() {
            return new Ticker();
        }
    }

    static class Ticker {
        @Scheduled(fixedDelay = 100)
        void tick() {
            Extras.TICKS.incrementAndGet();
        }
    }
}
