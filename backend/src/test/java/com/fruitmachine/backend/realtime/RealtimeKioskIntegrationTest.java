package com.fruitmachine.backend.realtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.dispense.service.DispenseService;
import com.fruitmachine.backend.dispense.service.MachineCommandGateway;
import com.fruitmachine.backend.inventory.job.InventoryExpiryJob;
import com.fruitmachine.backend.machine.service.MachinePresenceService;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/** Issue #187: kiosk connections. A kiosk hears of the orders and the catalog of its own machine and of nothing else. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.config.import=", "app.realtime.enabled=true",
        "app.realtime.allowed-origins=" + RealtimeClient.ORIGIN})
@Import(RealtimeKioskIntegrationTest.Transport.class)
@ExtendWith(OutputCaptureExtension.class)
class RealtimeKioskIntegrationTest extends AbstractWebhookIntegrationTest {
    private static final String ORDER = "ORDER", CATALOG = "CATALOG";

    @LocalServerPort int port;
    @Autowired RealtimeSessions sessions;
    @Autowired TransactionTemplate transactions;
    @Autowired ApplicationEventPublisher publisher;
    @Autowired MachinePresenceService presence;
    @Autowired InventoryExpiryJob expiryJob;
    @Autowired DispenseService dispense;
    @Autowired SlidingWindowRateLimiter limiter;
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

    private RealtimeClient anonymous() {
        return keep(RealtimeClient.open(port));
    }

    private RealtimeClient connect(TestDataFactory.Account account) {
        return keep(RealtimeClient.ready(port, account.token()));
    }

    private RealtimeClient kiosk(String key) {
        return keep(RealtimeClient.readyKiosk(port, key));
    }

    /** Everything that happened so far has been delivered and is forgotten. */
    private void settle() {
        RealtimeClient.pause(600);
        clients.forEach(client -> client.received.clear());
    }

    private void silent(RealtimeClient client) {
        RealtimeClient.pause(600);
        assertThat(client.received).isEmpty();
    }

    private String machineCode(UUID machine) {
        return jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, machine);
    }

    private UUID credential(UUID machine) {
        return jdbc.queryForObject("SELECT id FROM kiosk_credentials WHERE machine_id = ? AND status = 'ACTIVE'", UUID.class, machine);
    }

    // ---- 1. authentication ----

    @Test
    void aKioskConnectsWithItsKeyAndNothingElse(CapturedOutput output) throws Exception {
        Shop shop = shop(1);
        RealtimeClient client = kiosk(shop.key());
        assertThat(client.received.getFirst()).isEqualTo(json.readTree("{\"type\":\"READY\",\"heartbeatSeconds\":25}"));
        RealtimeClient.waitUntil(() -> count("SELECT count(*) FROM kiosk_credentials WHERE machine_id = ? AND last_used_at IS NOT NULL", shop.machineId()) == 1,
                Duration.ofSeconds(3), () -> "last_used_at not written");

        String wrong = shop.key().substring(0, shop.key().length() - 4) + "AAAA";
        assertThat(anonymous().authKiosk(wrong).closeCode()).isEqualTo(4401);
        assertThat(anonymous().authKiosk("nonsense").closeCode()).isEqualTo(4401);
        assertThat(anonymous().send("{\"type\":\"AUTH\"}").closeCode()).isEqualTo(4401);
        assertThat(anonymous().send("{\"type\":\"AUTH\",\"kioskKey\":5}").closeCode()).isEqualTo(4401);
        assertThat(anonymous().send("{\"type\":\"AUTH\",\"accessToken\":\"" + admin.token() + "\",\"kioskKey\":\"" + shop.key() + "\"}").closeCode()).isEqualTo(4401);
        // A key is no access token and the other way round.
        assertThat(anonymous().auth(shop.key()).closeCode()).isEqualTo(4401);
        assertThat(anonymous().authKiosk(admin.token()).closeCode()).isEqualTo(4401);
        assertThat(output.getAll()).doesNotContain(shop.key()).doesNotContain(wrong).doesNotContain("kioskKey");
    }

    @Test
    void aSecondAuthMustUseTheSameKey() throws Exception {
        Shop first = shop(1), second = shop(1);
        RealtimeClient client = kiosk(first.key());
        client.authKiosk(first.key());
        RealtimeClient.waitUntil(() -> client.received.stream().filter(m -> m.path("type").asText().equals("READY")).count() == 2, Duration.ofSeconds(2), () -> "no second READY");
        assertThat(client.auth(admin.token()).closeCode()).isEqualTo(4401);
        assertThat(kiosk(first.key()).authKiosk(second.key()).closeCode()).isEqualTo(4401);
        assertThat(connect(admin).authKiosk(first.key()).closeCode()).isEqualTo(4401);
    }

    @Test
    void aKeyHasThreeConnections() throws Exception {
        Shop shop = shop(1), other = shop(1);
        for (int i = 0; i < 3; i++) kiosk(shop.key());
        assertThat(anonymous().authKiosk(shop.key()).closeCode()).isEqualTo(4429);
        kiosk(other.key());
    }

    @Test
    void aKeyDoesNotExpireWithTime() throws Exception {
        RealtimeClient client = kiosk(shop(1).key());
        clock.advance(Duration.ofDays(2));
        RealtimeClient.pause(800);
        assertThat(client.isOpen()).isTrue();
        clock.reset();
    }

    @Test
    void aKeyThatEndsClosesItsConnectionsAndNoOther() throws Exception {
        Shop shop = shop(1), other = shop(1);
        RealtimeClient bystander = kiosk(other.key()), user = connect(admin);

        RealtimeClient revoked = kiosk(shop.key());
        fixtures.api("POST", "/api/v1/machines/" + shop.machineId() + "/kiosk-credentials/" + credential(shop.machineId()) + "/revoke", null, admin.token(), 200);
        assertThat(revoked.closeCode()).isEqualTo(4401);
        assertThat(anonymous().authKiosk(shop.key()).closeCode()).isEqualTo(4401);

        String second = issueKey(shop.machineId());
        RealtimeClient rotated = kiosk(second);
        String third = issueKey(shop.machineId());
        assertThat(rotated.closeCode()).isEqualTo(4401);

        RealtimeClient replaced = kiosk(third);
        limiter.reset();
        String code = fixtures.api("POST", "/api/v1/machines/" + shop.machineId() + "/kiosk-pairing-codes", null, admin.token(), 201).path("code").asText();
        JsonNode paired = fixtures.response("POST", "/api/v1/public/kiosk-pairings", Map.of("code", code), null, 201);
        assertThat(replaced.closeCode()).isEqualTo(4401);
        String fourth = paired.findValue("kioskKey").asText();

        RealtimeClient unpaired = kiosk(fourth);
        kioskJson("POST", "/api/v1/kiosk/unpair", fourth, null, 200);
        assertThat(unpaired.closeCode()).isEqualTo(4401);

        assertThat(bystander.isOpen()).isTrue();
        assertThat(user.isOpen()).isTrue();
    }

    // ---- 2. orders ----

    @Test
    void theLifeOfAnOrderReachesTheKioskOfItsMachineOnly() throws Exception {
        Shop mine = shop(3), theirs = shop(3);
        RealtimeClient a = kiosk(mine.key()), b = kiosk(theirs.key());
        settle();
        PlacedOrder order = placeOrder(mine);
        JsonNode message = a.awaitChange(ORDER, order.orderId());
        var fields = new ArrayList<String>();
        message.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactly("type", "eventId", "topic", "id", "machineId", "at");
        assertThat(message.path("machineId").asText()).isEqualTo(mine.machineId().toString());
        a.awaitChange(CATALOG, mine.machineId());
        pay(order, 201);
        settle();

        paid(referenceOf(order.orderId()), "TXN-" + order.orderId(), orderTotal(order.orderId()));
        a.awaitChange(ORDER, order.orderId());
        assertThat(kioskOrder(order).path("status").asText()).isNotEqualTo("PENDING_PAYMENT");
        settle();
        String command = jdbc.queryForObject("SELECT command_code FROM dispense_commands WHERE order_id = ?", String.class, order.orderId());
        dispense.handleMachineEvent(machineCode(mine.machineId()), DispenseService.EVENT_COMPLETED, command);
        a.awaitChange(ORDER, order.orderId());
        a.awaitChange(CATALOG, mine.machineId());
        settle();

        PlacedOrder cancelled = placeOrder(mine);
        settle();
        kioskCall("POST", cancelled.order() + "/cancel", mine.key(), null);
        a.awaitChange(ORDER, cancelled.orderId());
        settle();

        PlacedOrder failed = placeOrder(mine);
        pay(failed, 201);
        paid(referenceOf(failed.orderId()), "TXN-" + failed.orderId(), orderTotal(failed.orderId()));
        settle();
        dispense.handleMachineEvent(machineCode(mine.machineId()), DispenseService.EVENT_ABORTED,
                jdbc.queryForObject("SELECT command_code FROM dispense_commands WHERE order_id = ?", String.class, failed.orderId()));
        a.awaitChange(ORDER, failed.orderId());
        silent(b);
        // The failure also changed a refund, an alert, a notification, the machine and its stock.
        assertThat(a.received).allMatch(m -> Set.of(ORDER, CATALOG).contains(m.path("topic").asText()));
    }

    @Test
    void anOrderExpiredByTheSweepReachesTheKiosk() throws Exception {
        Shop mine = shop(2);
        PlacedOrder order = placeOrder(mine);
        RealtimeClient a = kiosk(mine.key()), b = kiosk(shop(1).key());
        settle();
        clock.advance(Duration.ofMinutes(6));
        assertThat(expiry.sweep()).isEqualTo(1);
        a.awaitChange(ORDER, order.orderId());
        a.awaitChange(CATALOG, mine.machineId());
        silent(b);
        clock.reset();
    }

    // ---- 3. catalog ----

    @Test
    void stockGatesStatusAndConnectionOfAMachineChangeItsCatalogOnly() throws Exception {
        Shop mine = shop(2);
        RealtimeClient a = kiosk(mine.key()), b = kiosk(shop(1).key());
        settle();
        load(fixtures.batch(mine.productId(), 2, admin.token()), mine.slotId(), 2);
        assertThat(a.awaitChange(CATALOG, mine.machineId()).path("machineId").asText()).isEqualTo(mine.machineId().toString());
        settle();

        jdbc.update("UPDATE product_batches SET manufactured_at = now() - interval '3 days', expires_at = now() - interval '1 minute' WHERE product_id = ?", mine.productId());
        assertThat(expiryJob.sweep(clock.instant())).isGreaterThanOrEqualTo(4);
        a.awaitChange(CATALOG, mine.machineId());
        settle();

        // A gate moved by a command publishes MACHINE (RealtimeOperationsIntegrationTest); here only what a kiosk makes of it.
        transactions.executeWithoutResult(status -> publisher.publishEvent(DataChangedEvent.of(RealtimeTopic.MACHINE, mine.machineId(), mine.machineId())));
        a.awaitChange(CATALOG, mine.machineId());
        settle();

        fixtures.api("PATCH", "/api/v1/machines/" + mine.machineId() + "/status", Map.of("status", "MAINTENANCE"), admin.token(), 200);
        a.awaitChange(CATALOG, mine.machineId());
        assertThat(kioskData("GET", "/api/v1/kiosk/catalog", mine.key(), null, 200).path("acceptingOrders").asBoolean()).isFalse();
        settle();

        clock.advance(Duration.ofSeconds(1));
        presence.offline(mine.machineId(), machineCode(mine.machineId()), clock.instant());
        a.awaitChange(CATALOG, mine.machineId());
        silent(b);
        assertThat(a.received).allMatch(m -> m.path("topic").asText().equals(CATALOG));
    }

    @Test
    void twoMachinesThatChangeTogetherEachTellTheirOwnKiosk() throws Exception {
        Shop first = shop(1), second = shop(1);
        RealtimeClient a = kiosk(first.key()), b = kiosk(second.key());
        settle();
        transactions.executeWithoutResult(status -> {
            publisher.publishEvent(DataChangedEvent.of(RealtimeTopic.INVENTORY, first.slotId(), first.machineId()));
            publisher.publishEvent(DataChangedEvent.of(RealtimeTopic.INVENTORY, second.slotId(), second.machineId()));
            publisher.publishEvent(DataChangedEvent.of(RealtimeTopic.MACHINE, first.machineId(), first.machineId()));
        });
        a.awaitChange(CATALOG, first.machineId());
        b.awaitChange(CATALOG, second.machineId());
        RealtimeClient.pause(600);
        assertThat(a.received).hasSize(1);
        assertThat(b.received).hasSize(1);
    }

    @Test
    void productsBatchesAndTheDiscountChangeEveryCatalog() throws Exception {
        Shop mine = shop(1);
        RealtimeClient a = kiosk(mine.key()), b = kiosk(shop(1).key()), manager = connect(admin), worker = connect(staff);
        String product = "/api/v1/products/" + mine.productId();
        UUID batch = jdbc.queryForObject("SELECT id FROM product_batches WHERE product_id = ?", UUID.class, mine.productId());
        jdbc.update("UPDATE product_batches SET sale_blocked = TRUE, sale_blocked_at = now(), sale_block_reason = 'x', version = version + 1 WHERE id = ?", batch);
        settle();
        List<Change> changes = List.of(
                () -> fixtures.api("PUT", product, Map.of("name", "Tô khác", "price", "36000"), admin.token(), 200),
                () -> fixtures.api("PATCH", product + "/status", Map.of("status", "INACTIVE"), admin.token(), 200),
                () -> assertThat(mvc.perform(multipart(org.springframework.http.HttpMethod.PUT, product + "/image")
                        .file(new MockMultipartFile("file", "p.jpg", "image/jpeg", TestDataFactory.photo())).header("Authorization", "Bearer " + admin.token()))
                        .andReturn().getResponse().getStatus()).isEqualTo(200),
                () -> fixtures.response("DELETE", product + "/image", null, admin.token(), 200),
                () -> fixtures.api("POST", "/api/v1/product-batches/" + batch + "/unblock-sale", Map.of("note", "Lô ổn"), admin.token(), 200),
                () -> {
                    JsonNode now = fixtures.api("GET", "/api/v1/pricing/near-expiry-discount", null, admin.token(), 200);
                    var body = Map.of("enabled", !now.path("enabled").asBoolean(), "percent", now.path("percent").asInt(), "version", now.path("version").asLong());
                    fixtures.api("PUT", "/api/v1/pricing/near-expiry-discount", body, admin.token(), 200);
                });
        for (Change change : changes) {
            change.run();
            assertThat(a.awaitChange(CATALOG, null).has("machineId")).isFalse();
            b.awaitChange(CATALOG, null);
            RealtimeClient.pause(600);
            assertThat(manager.changes(CATALOG) + worker.changes(CATALOG)).isZero();
            settle();
        }
    }

    private interface Change {
        void run() throws Exception;
    }

    // ---- 4. nothing else ----

    @Test
    void aKioskHearsOfNoOtherTopicAndOfNoChangeWithoutAMachine() throws Exception {
        Shop mine = shop(1);
        RealtimeClient a = kiosk(mine.key());
        settle();
        UUID sentinel = UUID.randomUUID();
        transactions.executeWithoutResult(status -> {
            for (RealtimeTopic topic : RealtimeTopic.values())
                if (!Set.of("ORDER", "CATALOG", "INVENTORY", "MACHINE").contains(topic.name()))
                    publisher.publishEvent(DataChangedEvent.of(topic, UUID.randomUUID(), mine.machineId()));
            publisher.publishEvent(DataChangedEvent.of(RealtimeTopic.ORDER, UUID.randomUUID(), null));
            publisher.publishEvent(DataChangedEvent.of(RealtimeTopic.ORDER, UUID.randomUUID(), UUID.randomUUID()));
            publisher.publishEvent(DataChangedEvent.to(admin.id(), RealtimeTopic.WORK_ORDER, UUID.randomUUID(), mine.machineId()));
            publisher.publishEvent(DataChangedEvent.of(RealtimeTopic.ORDER, sentinel, mine.machineId()));
        });
        a.awaitChange(ORDER, sentinel);
        RealtimeClient.pause(600);
        assertThat(a.received).hasSize(1);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Transport {
        @Bean
        @Primary
        MachineCommandGateway deliveringGateway() {
            return (machineCode, commandCode, columnCode) -> true;
        }
    }
}
