package com.fruitmachine.backend.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.support.AbstractCoreIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** Issue #104: role permissions are fixed (no editing API) and GET /auth/me returns the caller's current permissions. */
class FixedRolePermissionsIntegrationTest extends AbstractCoreIntegrationTest {
    static final UUID STAFF_ROLE = UUID.fromString("10000000-0000-0000-0000-000000000002");

    static List<String> texts(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(node -> out.add(node.asText()));
        return out;
    }

    List<String> codesOf(String role) {
        return jdbc.queryForList("SELECT p.code FROM role_permissions rp JOIN permissions p ON p.id = rp.permission_id JOIN roles r ON r.id = rp.role_id "
                + "WHERE r.name = ?", String.class, role).stream().sorted().toList();
    }

    @Test
    void thePermissionEditingApiIsGone() throws Exception {
        for (String[] call : new String[][]{{"GET", "/api/v1/permissions"}, {"GET", "/api/v1/roles"}, {"GET", "/api/v1/roles/" + STAFF_ROLE},
                {"PUT", "/api/v1/roles/" + STAFF_ROLE + "/permissions"}}) {
            for (String token : List.of(admin.token(), staff.token())) {
                var builder = request(HttpMethod.valueOf(call[0]), call[1]).header("Authorization", "Bearer " + token);
                if (call[0].equals("PUT")) builder.contentType("application/json").content("{\"permissions\":[\"PRODUCT_READ\"]}");
                assertThat(mvc.perform(builder).andReturn().getResponse().getStatus()).as("%s %s", call[0], call[1]).isEqualTo(404);
            }
        }
    }

    @Test
    void meReturnsTheProfileRolesAndPermissionsFromTheDatabase() throws Exception {
        for (var account : Map.of("ADMIN", admin, "STAFF", staff).entrySet()) {
            var response = mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + account.getValue().token())).andReturn().getResponse();
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
            var me = json.readTree(response.getContentAsString()).path("data");
            var row = jdbc.queryForMap("SELECT email, full_name FROM users WHERE id = ?", account.getValue().id());
            assertThat(me.fieldNames()).toIterable().containsExactlyInAnyOrder("id", "email", "fullName", "roles", "permissions", "mustChangePassword");
            // Issue #160.
            assertThat(me.path("mustChangePassword").asBoolean()).isFalse();
            assertThat(me.path("id").asText()).isEqualTo(account.getValue().id().toString());
            assertThat(me.path("email").asText()).isEqualTo(row.get("email"));
            assertThat(me.path("fullName").asText()).isEqualTo(row.get("full_name"));
            assertThat(texts(me.path("roles"))).containsExactly(account.getKey());
            assertThat(texts(me.path("permissions"))).isSorted().doesNotHaveDuplicates().isEqualTo(codesOf(account.getKey()));
        }
        assertThat(codesOf("ADMIN")).containsExactlyInAnyOrderElementsOf(Permissions.ALL).containsAll(codesOf("STAFF"));
    }

    @Test
    void aRoleChangeShowsOnTheNextCallWithTheSameTokenAndTwoRolesAreMergedWithoutDuplicates() throws Exception {
        var account = fixtures.staff(admin.token(), PASSWORD);
        assertThat(texts(fixtures.api("GET", "/api/v1/auth/me", null, account.token(), 200).path("permissions"))).doesNotContain("USER_WRITE");
        jdbc.update("INSERT INTO user_roles (user_id, role_id) SELECT ?, id FROM roles WHERE name = 'ADMIN'", account.id());
        var both = fixtures.api("GET", "/api/v1/auth/me", null, account.token(), 200);
        assertThat(texts(both.path("roles"))).containsExactly("ADMIN", "STAFF");
        assertThat(texts(both.path("permissions"))).isSorted().doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(Permissions.ALL);
        jdbc.update("DELETE FROM user_roles WHERE user_id = ?", account.id());
        var none = fixtures.api("GET", "/api/v1/auth/me", null, account.token(), 200);
        assertThat(none.path("roles")).isEmpty();
        assertThat(none.path("permissions")).isEmpty();
    }

    @Test
    void meNeedsAnActiveUser() throws Exception {
        fixtures.response("GET", "/api/v1/auth/me", null, null, 401);
        UUID machine = fixtures.machine(admin.token());
        String key = fixtures.api("POST", "/api/v1/machines/" + machine + "/kiosk-credentials", null, admin.token(), 201).path("apiKey").asText();
        assertThat(mvc.perform(get("/api/v1/auth/me").header("X-Kiosk-Key", key)).andReturn().getResponse().getStatus()).isEqualTo(401);
        var account = fixtures.staff(admin.token(), PASSWORD);
        jdbc.update("UPDATE users SET status = 'INACTIVE' WHERE id = ?", account.id());
        fixtures.response("GET", "/api/v1/auth/me", null, account.token(), 401);
    }
}
