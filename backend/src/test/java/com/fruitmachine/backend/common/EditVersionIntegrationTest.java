package com.fruitmachine.backend.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.machine.repository.MachineRepository;
import com.fruitmachine.backend.machine.repository.MachineSlotRepository;
import com.fruitmachine.backend.machine.service.MachinePresenceService;
import com.fruitmachine.backend.support.AbstractOrderIntegrationTest;
import com.fruitmachine.backend.media.MediaFixtures;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/** Issue #166: the optional version of a form; a stale one is refused with 409 STALE_VERSION, system writes never make a machine or slot stale. */
class EditVersionIntegrationTest extends AbstractOrderIntegrationTest {
    @Autowired MachinePresenceService presence;
    @Autowired MachineRepository machines;
    @Autowired MachineSlotRepository slots;
    @Autowired TransactionTemplate transactions;

    static void stale(JsonNode error, long current) {
        assertThat(error.path("code").asText()).isEqualTo("STALE_VERSION");
        assertThat(error.path("params").path("currentVersion").asLong()).isEqualTo(current);
    }

    Map<String, Object> productBody(String name, Long version) {
        var body = new HashMap<String, Object>();
        body.put("name", name);
        body.put("price", "35000.00");
        if (version != null) body.put("version", version);
        return body;
    }

    int imageStatus(String path, long version) throws Exception {
        var request = multipart(HttpMethod.PUT, path).file(new MockMultipartFile("file", "p.png", "image/png", MediaFixtures.image("png", 30, 30)))
                .param("version", String.valueOf(version)).header("Authorization", "Bearer " + admin.token());
        return mvc.perform(request).andReturn().getResponse().getStatus();
    }

    @Test
    void aProductEditWithAStaleVersionIsRefusedAndOneWithoutVersionIsNotChecked() throws Exception {
        UUID product = createProduct("Xoài", "35000");
        String path = "/api/v1/products/" + product;
        long read = fixtures.api("GET", path, null, admin.token(), 200).path("version").asLong();
        var first = fixtures.api("PUT", path, productBody("Xoài cát", read), admin.token(), 200);
        assertThat(first.path("version").asLong()).isEqualTo(read + 1);
        // The second person read the same version.
        stale(fixtures.response("PUT", path, productBody("Xoài keo", read), admin.token(), 409), read + 1);
        assertThat(fixtures.api("GET", path, null, admin.token(), 200).path("name").asText()).isEqualTo("Xoài cát");
        // Older forms: no check.
        fixtures.api("PUT", path, productBody("Xoài 1", null), admin.token(), 200);
        long now = fixtures.api("PUT", path, productBody("Xoài 2", null), admin.token(), 200).path("version").asLong();
        stale(fixtures.response("PATCH", path + "/status", Map.of("status", "INACTIVE", "version", now - 1), admin.token(), 409), now);
        stale(fixtures.response("DELETE", path + "/image?version=" + (now - 1), null, admin.token(), 409), now);
        assertThat(imageStatus(path + "/image", now - 1)).isEqualTo(409);
        assertThat(fixtures.api("PATCH", path + "/status", Map.of("status", "INACTIVE", "version", now), admin.token(), 200).path("version").asLong()).isEqualTo(now + 1);
    }

    @Test
    void unblockingABatchWithAStaleVersionIsRefused() throws Exception {
        UUID product = createProduct("Ổi", "35000");
        UUID batch = shortBatch(product, 5, Duration.ofDays(3).toSeconds());
        jdbc.update("UPDATE product_batches SET sale_blocked = TRUE, sale_blocked_at = now(), sale_block_reason = 'x', version = version + 1 WHERE id = ?", batch);
        long current = fixtures.api("GET", "/api/v1/product-batches/" + batch, null, admin.token(), 200).path("version").asLong();
        String unblock = "/api/v1/product-batches/" + batch + "/unblock-sale";
        stale(fixtures.response("POST", unblock, Map.of("note", "Lô ổn", "version", current - 1), admin.token(), 409), current);
        assertThat(jdbc.queryForObject("SELECT sale_blocked FROM product_batches WHERE id = ?", Boolean.class, batch)).isTrue();
        assertThat(fixtures.api("POST", unblock, Map.of("note", "Lô ổn", "version", current), admin.token(), 200).path("saleBlocked").asBoolean()).isFalse();
    }

    Map<String, Object> machineBody(String name, Long version) {
        var body = new HashMap<String, Object>();
        body.put("name", name);
        body.put("location", "Sảnh A");
        body.put("minTemperature", "2.00");
        body.put("maxTemperature", "8.00");
        if (version != null) body.put("version", version);
        return body;
    }

    @Test
    void heartbeatsAndSystemWritesNeverMakeAMachineEditStale() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        String code = jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, machine);
        String path = "/api/v1/machines/" + machine;
        long read = fixtures.api("GET", path, null, admin.token(), 200).path("version").asLong();
        // Heartbeats every 30 s and a system write through JPA while the Admin has the form open.
        Instant at = clock.instant().truncatedTo(ChronoUnit.MICROS);
        for (int i = 1; i <= 3; i++)
            presence.heartbeat(machine, code, new MachinePresenceService.Heartbeat(30L * i, "1.2.3", (short) -60, 100_000L, 1 + i), at.plusSeconds(30L * i));
        transactions.executeWithoutResult(s -> machines.findById(machine).orElseThrow().setFirmwareVersion("1.2.4"));
        assertThat(fixtures.api("GET", path, null, admin.token(), 200).path("version").asLong()).isEqualTo(read);
        var saved = fixtures.api("PUT", path, machineBody("Máy sảnh", read), admin.token(), 200);
        assertThat(saved.path("version").asLong()).isEqualTo(read + 1);
        // A second Admin with the same version.
        stale(fixtures.response("PUT", path, machineBody("Máy khác", read), admin.token(), 409), read + 1);
        stale(fixtures.response("PATCH", path + "/status", Map.of("status", "MAINTENANCE", "version", read), admin.token(), 409), read + 1);
        stale(fixtures.response("DELETE", path + "/image?version=" + read, null, admin.token(), 409), read + 1);
        assertThat(imageStatus(path + "/image", read)).isEqualTo(409);
        // A system write that loaded the machine before the edit cannot put the old version back.
        try (var other = Executors.newSingleThreadExecutor()) {
            transactions.executeWithoutResult(s -> {
                var stale = machines.findById(machine).orElseThrow();
                try {
                    other.submit(() -> fixtures.api("PATCH", path + "/status", Map.of("status", "MAINTENANCE", "version", read + 1), admin.token(), 200)).get();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                stale.setUptimeSeconds(999L);
                machines.flush();
            });
        }
        assertThat(jdbc.queryForObject("SELECT edit_version FROM machines WHERE id = ?", Long.class, machine)).isEqualTo(read + 2);
        assertThat(fixtures.api("PUT", path, machineBody("Máy sảnh", null), admin.token(), 200).path("version").asLong()).isEqualTo(read + 3);
    }

    @Test
    void gateAndHeadUpdatesNeverMakeASlotEditStaleAndAStaleThresholdEditIsRefused() throws Exception {
        UUID machine = fixtures.machine(admin.token()), slot = createSlot(machine, "A", 8);
        String path = "/api/v1/machines/" + machine + "/slots/" + slot;
        long read = fixtures.api("GET", path, null, admin.token(), 200).path("version").asLong();
        // MQTT gate / head state while the Admin edits, through JPA and SQL.
        transactions.executeWithoutResult(s -> slots.findById(slot).orElseThrow().setHeadReady(false));
        jdbc.update("UPDATE machine_slots SET head_ready = TRUE, updated_at = GREATEST(now(), updated_at) WHERE id = ?", slot);
        var saved = fixtures.api("PUT", path, Map.of("capacity", 8, "lowStockThreshold", 2, "version", read), admin.token(), 200);
        assertThat(saved.path("version").asLong()).isEqualTo(read + 1);
        assertThat(saved.path("lowStockThreshold").asInt()).isEqualTo(2);
        stale(fixtures.response("PUT", path, Map.of("capacity", 8, "lowStockThreshold", 3, "version", read), admin.token(), 409), read + 1);
        stale(fixtures.response("PATCH", path + "/status", Map.of("status", "INACTIVE", "version", read), admin.token(), 409), read + 1);
        assertThat(fixtures.api("GET", path, null, admin.token(), 200).path("lowStockThreshold").asInt()).isEqualTo(2);
        // The slot list carries it too.
        JsonNode listed = fixtures.api("GET", "/api/v1/machines/" + machine + "/slots", null, admin.token(), 200).path("content").get(0);
        assertThat(listed.path("version").asLong()).isEqualTo(read + 1);
    }
}
