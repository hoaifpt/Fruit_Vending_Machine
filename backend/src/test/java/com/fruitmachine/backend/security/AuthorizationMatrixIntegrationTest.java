package com.fruitmachine.backend.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fruitmachine.backend.support.AbstractCoreIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * NFR-03 authorization matrix: every operation of api-contract/api.yaml x {anonymous, STAFF, ADMIN, KIOSK}, exact status code.
 * Path parameters are random UUIDs and bodies are "{}", so allowed calls end in 400/404/405 and never change data.
 * The baseline (src/test/resources/security/authorization-matrix-baseline.tsv) was recorded on the role-based code BEFORE issue #48;
 * the permission-based code must reproduce it exactly. Operations added by #48 are checked separately (NEW_OPERATIONS).
 * Re-record only deliberately: mvn test -Dtest=AuthorizationMatrixIntegrationTest -Dmatrix.record=true
 */
class AuthorizationMatrixIntegrationTest extends AbstractCoreIntegrationTest {
    static final Path BASELINE = Path.of("src/test/resources/security/authorization-matrix-baseline.tsv");
    /**
     * Physical column operations (MAINTENANCE_COMMAND_EXECUTE, INVENTORY_REMOVE_EXECUTE): STAFF and, since issue #104 (V34), ADMIN. Manual
     * removal was in the pre-#48 baseline; it is checked here instead.
     */
    static final Set<String> COLUMN_OPERATIONS = Set.of("POST /api/v1/machines/{machineId}/slots/{slotId}/maintenance-commands",
            "POST /api/v1/maintenance-commands/{id}/reconcile");
    /**
     * ADMIN-only operations added later: the audit log (#56, AUDIT_LOG_READ) and the
     * near-expiry discount change (#61, PRICING_MANAGE), product / machine images (#80, PRODUCT_WRITE / MACHINE_WRITE), work order
     * checklists (#82, WORK_ORDER_MANAGE / MAINTENANCE_PLAN_MANAGE).
     */
    static final Set<String> NEW_OPERATIONS = Set.of(
            // The machine's account on the MQTT broker (MACHINE_WRITE, reading included).
            "GET /api/v1/machines/{machineId}/mqtt-account", "POST /api/v1/machines/{machineId}/mqtt-account",
            "POST /api/v1/machines/{machineId}/mqtt-account/reset-password", "DELETE /api/v1/machines/{machineId}/mqtt-account",
            // Issue #160: an Administrator resets another user's password (USER_WRITE).
            "POST /api/v1/users/{id}/reset-password",
            // Issue #124 (V43): the Administrator's coordination work; Staff gets 403.
            "GET /api/v1/alerts", "GET /api/v1/alerts/{id}", "POST /api/v1/alerts/{id}/acknowledge", "POST /api/v1/alerts/{id}/resolve",
            "GET /api/v1/customer-reports", "GET /api/v1/customer-reports/{id}", "GET /api/v1/customer-reports/{id}/photos/{photoId}",
            "GET /api/v1/dashboard/overview", "POST /api/v1/inventory/{id}/remove",
            "POST /api/v1/customer-reports/{id}/confirm-refund", "POST /api/v1/customer-reports/{id}/check-batch",
            "POST /api/v1/product-batches/{id}/unblock-sale", "GET /api/v1/users/options", "PUT /api/v1/inventory-settings", "GET /api/v1/audit-logs", "GET /api/v1/audit-logs/{id}", "PUT /api/v1/pricing/near-expiry-discount",
            "POST /api/v1/machines/{machineId}/reset", "POST /api/v1/work-orders", "GET /api/v1/work-orders", "PATCH /api/v1/work-orders/{id}",
            "POST /api/v1/work-orders/{id}/assign", "POST /api/v1/work-orders/{id}/unassign", "POST /api/v1/work-orders/{id}/cancel",
            "POST /api/v1/work-orders/{id}/alerts", "DELETE /api/v1/work-orders/{id}/alerts/{alertId}", "POST /api/v1/alerts/{alertId}/work-orders",
            "GET /api/v1/machines/{machineId}/restock-suggestions", "POST /api/v1/machines/{machineId}/restock-work-orders",
            "POST /api/v1/work-orders/{id}/restock-lines", "PATCH /api/v1/work-orders/{id}/restock-lines/{lineId}",
            "DELETE /api/v1/work-orders/{id}/restock-lines/{lineId}", "POST /api/v1/maintenance-plans", "PATCH /api/v1/maintenance-plans/{id}",
            "POST /api/v1/maintenance-plans/{id}/activate", "POST /api/v1/maintenance-plans/{id}/deactivate", "POST /api/v1/maintenance-plans/{id}/generate-now",
            "POST /api/v1/payments/{paymentId}/refund", "GET /api/v1/refunds", "GET /api/v1/refunds/candidates", "GET /api/v1/refunds/summary",
            "POST /api/v1/customer-reports/{id}/review", "POST /api/v1/customer-reports/{id}/resolve", "POST /api/v1/customer-reports/{id}/reject",
            "POST /api/v1/machines/{id}/report-token/rotate", "GET /api/v1/reports/sales/summary", "GET /api/v1/reports/sales/timeseries",
            "GET /api/v1/reports/sales/peak-hours", "GET /api/v1/reports/sales/products", "GET /api/v1/reports/sales/machines",
            "GET /api/v1/reports/sales/export", "POST /api/v1/machines/{machineId}/kiosk-pairing-codes", "GET /api/v1/machines/{machineId}/kiosk-pairing-codes",
            "POST /api/v1/machines/{machineId}/kiosk-pairing-codes/{id}/cancel", "PUT /api/v1/products/{id}/image",
            "DELETE /api/v1/products/{id}/image", "PUT /api/v1/machines/{id}/image", "DELETE /api/v1/machines/{id}/image",
            "PUT /api/v1/work-orders/{id}/checklist", "PUT /api/v1/maintenance-plans/{id}/checklist",
            // Issue #93: planning work order tasks and plan task templates.
            "POST /api/v1/work-orders/{id}/tasks", "PATCH /api/v1/work-orders/{id}/tasks/{taskId}", "DELETE /api/v1/work-orders/{id}/tasks/{taskId}",
            "PUT /api/v1/maintenance-plans/{id}/tasks");
    /**
     * Added by #53, #56, #58 and #61: ADMIN and STAFF are allowed (MACHINE_READ, ALERT_READ, ALERT_MANAGE, PRICING_READ, or any
     * signed-in user for the own notifications and GET /auth/me, #104); anonymous and kiosk keys are unauthenticated here.
     */
    static final Set<String> NEW_READ_OPERATIONS = Set.of("GET /api/v1/auth/me", "POST /api/v1/auth/change-password", "GET /api/v1/inventory/batch-stock", "GET /api/v1/inventory/batch-stock/summary", "GET /api/v1/machines/{machineId}/stock-map", "GET /api/v1/machines/options",
            "GET /api/v1/products/options", "GET /api/v1/product-batches/options", "GET /api/v1/machines/{machineId}/telemetry", "GET /api/v1/machines/{machineId}/telemetry/latest",
            "GET /api/v1/machines/{machineId}/events", 
            "GET /api/v1/notifications/me", "GET /api/v1/notifications/me/unread-count",
            "POST /api/v1/notifications/{id}/read", "POST /api/v1/notifications/me/read-all", "GET /api/v1/pricing/near-expiry-discount", "GET /api/v1/inventory-settings",
            "GET /api/v1/maintenance-commands", "GET /api/v1/maintenance-commands/{id}", "GET /api/v1/work-orders/me",
            "GET /api/v1/work-orders/{id}", "GET /api/v1/work-orders/{id}/events", "POST /api/v1/work-orders/{id}/accept", "POST /api/v1/work-orders/{id}/decline",
            "POST /api/v1/work-orders/{id}/notes", "POST /api/v1/work-orders/{id}/check-in", "POST /api/v1/work-orders/{id}/check-out", "GET /api/v1/work-orders/{id}/work-log",
            "POST /api/v1/work-orders/{id}/restock-lines/{lineId}/loads", "GET /api/v1/work-orders/{id}/restock", "GET /api/v1/maintenance-plans",
            "GET /api/v1/maintenance-plans/upcoming", "GET /api/v1/maintenance-plans/{id}", "GET /api/v1/maintenance-plans/{id}/work-orders",
            "POST /api/v1/work-orders/{id}/attachments", "GET /api/v1/work-orders/{id}/attachments",
            "DELETE /api/v1/work-orders/{id}/attachments/{attachmentId}", "POST /api/v1/work-orders/{id}/checklist/{itemId}/check",
            // Issue #93: reading tasks and working them (WORK_ORDER_READ_ASSIGNED / WORK_ORDER_EXECUTE).
            "GET /api/v1/work-orders/{id}/tasks", "POST /api/v1/work-orders/{id}/tasks/{taskId}/done", "POST /api/v1/work-orders/{id}/tasks/{taskId}/skip",
            "POST /api/v1/work-orders/{id}/tasks/{taskId}/reopen",
            // Issue #125: the assignee (or a manager) records the inspection and the result.
            "POST /api/v1/work-orders/{id}/tasks/{taskId}/inspection", "POST /api/v1/work-orders/{id}/tasks/{taskId}/result");
    /** Issue #74: the public customer report form, the only anonymous operations under /api/v1 (any identity, never 401/403). */
    static final Set<String> PUBLIC_OPERATIONS = Set.of("GET /api/v1/public/order-reports/{orderToken}", "POST /api/v1/public/order-reports/{orderToken}/reports",
            "GET /api/v1/public/report-forms/{reportToken}",
            "POST /api/v1/public/report-forms/{reportToken}/reports", "POST /api/v1/public/kiosk-pairings",
            // Issue #141: the refresh token is the credential.
            "POST /api/v1/auth/refresh", "POST /api/v1/auth/logout",
            // Issue #143: forgot password.
            "POST /api/v1/auth/forgot-password", "POST /api/v1/auth/reset-password/verify", "POST /api/v1/auth/reset-password");
    /** Issue #74: kiosk-only operations added after the baseline (KIOSK allowed; anonymous 401; users 403). */
    static final Set<String> NEW_KIOSK_OPERATIONS = Set.of("GET /api/v1/kiosk/incident-report-link", "GET /api/v1/kiosk/orders/current",
            "POST /api/v1/kiosk/unpair");
    static final List<String> IDENTITIES = List.of("ANONYMOUS", "STAFF", "ADMIN", "KIOSK");

    record Operation(String method, String path) {
        String key() { return method + " " + path; }
    }

    static List<Operation> contractOperations() throws Exception {
        JsonNode contract = new ObjectMapper(new YAMLFactory()).readTree(Path.of("../api-contract/api.yaml").toFile());
        List<Operation> operations = new ArrayList<>();
        contract.path("paths").fields().forEachRemaining(path -> path.getValue().fieldNames().forEachRemaining(method -> {
            if (Set.of("get", "post", "put", "patch", "delete").contains(method)) operations.add(new Operation(method.toUpperCase(), path.getKey()));
        }));
        return operations;
    }

    static String concrete(String path) {
        // Random ids never match a row; {provider} uses the MOCK webhook, which rejects an unsigned body without side effects.
        return path.replace("{provider}", "mock").replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
    }

    int status(Operation operation, String identity, Map<String, String> credentials) throws Exception {
        var builder = request(HttpMethod.valueOf(operation.method()), concrete(operation.path()));
        if (Set.of("POST", "PUT", "PATCH").contains(operation.method())) builder.contentType("application/json").content("{}");
        switch (identity) {
            case "STAFF", "ADMIN" -> builder.header("Authorization", "Bearer " + credentials.get(identity));
            // Issue #78: unpair revokes the calling key, so it gets a throwaway key instead of the shared one.
            case "KIOSK" -> builder.header("X-Kiosk-Key", operation.key().equals("POST /api/v1/kiosk/unpair") ? throwawayKioskKey() : credentials.get(identity));
            default -> { }
        }
        return mvc.perform(builder).andReturn().getResponse().getStatus();
    }

    String throwawayKioskKey() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        return fixtures.api("POST", "/api/v1/machines/" + machine + "/kiosk-credentials", null, admin.token(), 201).path("apiKey").asText();
    }

    Map<String, String> credentials() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        String kioskKey = fixtures.api("POST", "/api/v1/machines/" + machine + "/kiosk-credentials", null, admin.token(), 201).path("apiKey").asText();
        return Map.of("STAFF", staff.token(), "ADMIN", admin.token(), "KIOSK", kioskKey);
    }

    @Test
    void everyContractOperationKeepsItsStatusForEveryIdentity() throws Exception {
        var credentials = credentials();
        Map<String, Integer> actual = new TreeMap<>();
        for (Operation operation : contractOperations()) {
            for (String identity : IDENTITIES) actual.put(operation.key() + "\t" + identity, status(operation, identity, credentials));
        }
        if (Boolean.getBoolean("matrix.record")) {
            var lines = new ArrayList<String>();
            lines.add("# operation\tidentity\tstatus  (recorded by AuthorizationMatrixIntegrationTest; see its javadoc)");
            actual.forEach((key, code) -> { if (!added(key)) lines.add(key + "\t" + code); });
            Files.createDirectories(BASELINE.getParent());
            Files.write(BASELINE, lines, StandardCharsets.UTF_8);
            return;
        }
        Map<String, Integer> expected = new TreeMap<>();
        for (String line : Files.readAllLines(BASELINE, StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] cells = line.split("\t");
            expected.put(cells[0] + "\t" + cells[1], Integer.parseInt(cells[2]));
        }
        Map<String, Integer> existing = new TreeMap<>(actual);
        existing.keySet().removeIf(AuthorizationMatrixIntegrationTest::added);
        assertThat(existing).as("access behaviour of every pre-#48 operation").isEqualTo(expected);

        // Added later: ADMIN and STAFF allowed; anonymous and kiosk keys are unauthenticated here.
        for (String operation : NEW_READ_OPERATIONS) {
            assertThat(actual).as(operation).containsEntry(operation + "\tANONYMOUS", 401).containsEntry(operation + "\tKIOSK", 401);
            for (String role : List.of("STAFF", "ADMIN")) assertThat(actual.get(operation + "\t" + role)).as(operation + " " + role).isNotIn(401, 403);
        }
        for (String operation : PUBLIC_OPERATIONS) {
            for (String identity : IDENTITIES) assertThat(actual.get(operation + "\t" + identity)).as(operation + " " + identity).isNotIn(401, 403);
        }
        for (String operation : NEW_KIOSK_OPERATIONS) {
            assertThat(actual).as(operation).containsEntry(operation + "\tANONYMOUS", 401).containsEntry(operation + "\tSTAFF", 403)
                    .containsEntry(operation + "\tADMIN", 403);
            assertThat(actual.get(operation + "\tKIOSK")).as(operation + " KIOSK").isNotIn(401, 403);
        }
        for (String operation : NEW_OPERATIONS) {
            assertThat(actual).as(operation).containsEntry(operation + "\tANONYMOUS", 401).containsEntry(operation + "\tKIOSK", 401)
                    .containsEntry(operation + "\tSTAFF", 403);
            assertThat(actual.get(operation + "\tADMIN")).as(operation + " ADMIN").isNotIn(401, 403);
        }
        for (String operation : COLUMN_OPERATIONS) {
            assertThat(actual).as(operation).containsEntry(operation + "\tANONYMOUS", 401).containsEntry(operation + "\tKIOSK", 401);
            for (String role : List.of("STAFF", "ADMIN")) assertThat(actual.get(operation + "\t" + role)).as(operation + " " + role).isNotIn(401, 403);
        }
    }

    private static boolean added(String key) {
        String operation = key.split("\t")[0];
        return NEW_OPERATIONS.contains(operation) || NEW_READ_OPERATIONS.contains(operation) || PUBLIC_OPERATIONS.contains(operation)
                || NEW_KIOSK_OPERATIONS.contains(operation) || COLUMN_OPERATIONS.contains(operation);
    }
}
