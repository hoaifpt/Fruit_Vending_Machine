package com.fruitmachine.backend.realtime;

import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.realtime.websocket.RealtimeSessions;
import com.fruitmachine.backend.support.AbstractCoreIntegrationTest;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/** Issue #183: the full queue, the heartbeat and the shutdown, with small limits. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.config.import=", "app.realtime.enabled=true",
        "app.realtime.allowed-origins=" + RealtimeClient.ORIGIN, "app.realtime.queue-capacity=5", "app.realtime.coalesce-window=PT1S", "app.realtime.heartbeat=PT1S"})
class RealtimeLimitsIntegrationTest extends AbstractCoreIntegrationTest {
    @LocalServerPort int port;
    @Autowired RealtimeSessions sessions;
    @Autowired TransactionTemplate transactions;
    @Autowired ApplicationEventPublisher publisher;

    @Test
    void aFullQueueKeepsOneReloadMessagePerTopicAndLosesNoReceiver() throws Exception {
        try (var client = RealtimeClient.ready(port, admin.token()); var worker = RealtimeClient.ready(port, staff.token())) {
            UUID alert = UUID.randomUUID();
            transactions.executeWithoutResult(status -> {
                publisher.publishEvent(DataChangedEvent.of(RealtimeTopic.ALERT, alert, null));
                publisher.publishEvent(DataChangedEvent.notification(UUID.randomUUID(), Set.of(admin.id())));
                for (int i = 0; i < 20; i++) publisher.publishEvent(DataChangedEvent.of(RealtimeTopic.ORDER, UUID.randomUUID(), null));
                // The queue is short again after ORDER was reduced: fill it, then two users' notifications are reduced to one message each.
                for (int i = 0; i < 4; i++) publisher.publishEvent(DataChangedEvent.of(RealtimeTopic.PAYMENT, UUID.randomUUID(), null));
                for (int i = 0; i < 3; i++) publisher.publishEvent(DataChangedEvent.notification(UUID.randomUUID(), Set.of(staff.id())));
            });
            client.awaitChange("ORDER", null);
            client.awaitChange("ALERT", alert);
            client.awaitChange("NOTIFICATION", null);
            worker.awaitChange("NOTIFICATION", null);
            RealtimeClient.pause(500);
            assertThat(client.changes("ORDER")).isEqualTo(1);
            assertThat(client.changes("NOTIFICATION")).isEqualTo(1);
            assertThat(worker.changes("NOTIFICATION")).isEqualTo(1);

            // Afterwards details are sent again.
            UUID order = UUID.randomUUID();
            transactions.executeWithoutResult(status -> publisher.publishEvent(DataChangedEvent.of(RealtimeTopic.ORDER, order, null)));
            client.awaitChange("ORDER", order);
        }
    }

    /** Issue #185: the readers of a topic and the users its events name are two audiences; neither is lost. */
    @Test
    void aFullQueueReloadsTheReadersAndEveryNamedUserOfWorkOrders() throws Exception {
        var other = fixtures.staff(admin.token(), PASSWORD);
        try (var manager = RealtimeClient.ready(port, admin.token()); var a = RealtimeClient.ready(port, staff.token()); var b = RealtimeClient.ready(port, other.token())) {
            transactions.executeWithoutResult(status -> {
                for (int i = 0; i < 20; i++) {
                    UUID order = UUID.randomUUID(), machine = UUID.randomUUID();
                    publisher.publishEvent(DataChangedEvent.of(RealtimeTopic.WORK_ORDER, order, machine));
                    publisher.publishEvent(DataChangedEvent.to(i % 2 == 0 ? staff.id() : other.id(), RealtimeTopic.WORK_ORDER, order, machine));
                }
            });
            for (var client : java.util.List.of(manager, a, b)) assertThat(client.awaitChange("WORK_ORDER", null).has("machineId")).isFalse();
            RealtimeClient.pause(500);
            for (var client : java.util.List.of(manager, a, b)) assertThat(client.changes("WORK_ORDER")).isEqualTo(1);
        }
    }

    /** Issue #187: "reload" of the orders is for every kiosk, without id and machine. */
    @Test
    void aFullQueueTellsEveryKioskOnceToReloadItsOrder() throws Exception {
        UUID first = fixtures.machine(admin.token()), second = fixtures.machine(admin.token());
        try (var a = RealtimeClient.readyKiosk(port, key(first)); var b = RealtimeClient.readyKiosk(port, key(second))) {
            RealtimeClient.pause(1500);
            a.received.clear();
            b.received.clear();
            transactions.executeWithoutResult(status -> {
                for (int i = 0; i < 20; i++) publisher.publishEvent(DataChangedEvent.of(RealtimeTopic.ORDER, UUID.randomUUID(), first));
            });
            for (var client : java.util.List.of(a, b)) assertThat(client.awaitChange("ORDER", null).has("machineId")).isFalse();
            RealtimeClient.pause(500);
            for (var client : java.util.List.of(a, b)) assertThat(client.received).hasSize(1);
        }
    }

    private String key(UUID machine) throws Exception {
        return fixtures.api("POST", "/api/v1/machines/" + machine + "/kiosk-credentials", null, admin.token(), 201).path("apiKey").asText();
    }

    @Test
    void aClientThatAnswersNoPingIsClosedAndOneThatDoesStays() throws Exception {
        try (var alive = RealtimeClient.ready(port, admin.token()); var dead = new SilentClient(port, staff.token())) {
            RealtimeClient.waitUntil(() -> sessions.authenticated().size() == 2, Duration.ofSeconds(2), () -> "not connected");
            RealtimeClient.waitUntil(() -> sessions.authenticated().size() == 1, Duration.ofSeconds(5), () -> "no heartbeat timeout");
            RealtimeClient.pause(1500);
            assertThat(alive.isOpen()).isTrue();
        }
    }

    @Test
    void stoppingTellsTheClientsToComeBack() {
        try (var client = RealtimeClient.ready(port, admin.token())) {
            sessions.stop();
            assertThat(client.closeCode()).isEqualTo(1012);
        } finally {
            sessions.start();
        }
    }
}
