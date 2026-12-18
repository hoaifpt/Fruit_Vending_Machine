package com.fruitmachine.backend.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.machine.service.MachinePresenceService;
import com.fruitmachine.backend.support.AbstractPaymentIntegrationTest;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.assertj.core.api.Assertions.assertThat;

/** Issue #151: a machine sells only while ACTIVE and connected (ONLINE or WARNING). */
class MachineOfflineSalesIntegrationTest extends AbstractPaymentIntegrationTest {
    private static final String CATALOG = "/api/v1/kiosk/catalog", ORDERS = "/api/v1/kiosk/orders";

    @Autowired MachinePresenceService presence;

    @BeforeEach
    void realConnectivity() {
        // The machine's connection is what these tests are about: no simulated heartbeats.
        simulateHeartbeats = false;
    }

    private Shop connectedShop() throws Exception {
        Shop shop = shop(3);
        presence.touch(shop.machineId(), code(shop), clock.instant());
        return shop;
    }

    private String code(Shop shop) {
        return jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, shop.machineId());
    }

    private JsonNode catalog(Shop shop) throws Exception {
        return kioskData("GET", CATALOG, shop.key(), null, 200);
    }

    private long orders(Shop shop) {
        return count("SELECT count(*) FROM orders WHERE machine_id = ?", shop.machineId());
    }

    private long reserved(Shop shop) {
        return count("SELECT count(*) FROM inventory_items WHERE slot_id = ? AND status = 'RESERVED'", shop.slotId());
    }

    private long payments(Shop shop) {
        return count("SELECT count(*) FROM payments p JOIN orders o ON o.id = p.order_id WHERE o.machine_id = ?", shop.machineId());
    }

    private void assertSells(Shop shop) throws Exception {
        JsonNode catalog = catalog(shop);
        assertThat(catalog.path("acceptingOrders").asBoolean()).isTrue();
        assertThat(catalog.path("reason").isNull()).isTrue();
        assertThat(catalog.path("products")).isNotEmpty();
    }

    private void assertRefused(Shop shop, String reason, String code) throws Exception {
        JsonNode catalog = catalog(shop);
        assertThat(catalog.path("acceptingOrders").asBoolean()).isFalse();
        assertThat(catalog.path("reason").asText()).isEqualTo(reason);
        assertThat(catalog.path("products")).isEmpty();
        long orders = orders(shop), reserved = reserved(shop), payments = payments(shop);
        JsonNode refused = kioskJson("POST", ORDERS, shop.key(), orderBody(shop.productId()), 409);
        assertThat(refused.path("code").asText()).isEqualTo(code);
        // Nothing reserved, no order, no payment link.
        assertThat(orders(shop)).isEqualTo(orders);
        assertThat(reserved(shop)).isEqualTo(reserved);
        assertThat(payments(shop)).isEqualTo(payments);
    }

    @Test
    void anOnlineActiveMachineSells() throws Exception {
        Shop shop = connectedShop();
        assertSells(shop);
        JsonNode order = kioskData("POST", ORDERS, shop.key(), orderBody(shop.productId()), 201);
        assertThat(order.path("status").asText()).isEqualTo("PENDING_PAYMENT");
    }

    @Test
    void theLastWillStopsSalesAndTheNextMessageResumesThem() throws Exception {
        Shop shop = connectedShop();
        clock.advance(Duration.ofSeconds(5));
        presence.offline(shop.machineId(), code(shop), clock.instant());
        assertRefused(shop, "OFFLINE", "MACHINE_OFFLINE");
        JsonNode refused = kioskJson("POST", ORDERS, shop.key(), orderBody(shop.productId()), 409);
        assertThat(refused.path("params").path("machineCode").asText()).isEqualTo(code(shop));

        // Back online: the next heartbeat; nothing to reset.
        clock.advance(Duration.ofSeconds(5));
        presence.touch(shop.machineId(), code(shop), clock.instant());
        assertSells(shop);
        kioskData("POST", ORDERS, shop.key(), orderBody(shop.productId()), 201);
    }

    @Test
    void aSilentMachineSellsWhileWarningAndStopsOnceOffline() throws Exception {
        Shop shop = connectedShop();
        clock.advance(Duration.ofSeconds(90));
        assertSells(shop);
        clock.advance(Duration.ofSeconds(91));
        assertRefused(shop, "OFFLINE", "MACHINE_OFFLINE");
        presence.touch(shop.machineId(), code(shop), clock.instant());
        assertSells(shop);
    }

    @Test
    void aMachineNeverSeenIsOffline() throws Exception {
        Shop shop = shop(3);
        assertThat(jdbc.queryForObject("SELECT last_seen_at FROM machines WHERE id = ?", java.sql.Timestamp.class, shop.machineId())).isNull();
        assertRefused(shop, "OFFLINE", "MACHINE_OFFLINE");
    }

    @Test
    void maintenanceComesFirstAndHasItsOwnCode() throws Exception {
        Shop shop = connectedShop();
        jdbc.update("UPDATE machines SET status = 'MAINTENANCE' WHERE id = ?", shop.machineId());
        assertRefused(shop, "MAINTENANCE", "MACHINE_NOT_ACCEPTING_ORDERS");
        JsonNode refused = kioskJson("POST", ORDERS, shop.key(), orderBody(shop.productId()), 409);
        assertThat(refused.path("params").path("reason").asText()).isEqualTo("MAINTENANCE");
        // Offline in MAINTENANCE still reports MAINTENANCE.
        presence.offline(shop.machineId(), code(shop), clock.instant().plusSeconds(1));
        assertThat(catalog(shop).path("reason").asText()).isEqualTo("MAINTENANCE");
        jdbc.update("UPDATE machines SET status = 'INACTIVE' WHERE id = ?", shop.machineId());
        assertThat(catalog(shop).path("reason").asText()).isEqualTo("INACTIVE");
    }
}
