package com.fruitmachine.backend.audit;

import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Behind Caddy the remote address is the proxy's. The address stored with an audit row and a refresh token is the client's: X-Forwarded-For,
 * honoured only from a trusted proxy (REPORT_TRUSTED_PROXIES), as for the public report form.
 */
@TestPropertySource(properties = "app.public-report.trusted-proxies=172.30.0.10")
class ClientAddressIntegrationTest extends AbstractWebhookIntegrationTest {
    static final String PROXY = "172.30.0.10";

    String create(String remote, String forwardedFor) throws Exception {
        var request = MockMvcRequestBuilders.post("/api/v1/products").header("Authorization", "Bearer " + admin.token()).contentType("application/json")
                .content(json.writeValueAsString(Map.of("name", "Địa chỉ " + UUID.randomUUID(), "price", "20000")))
                .with(r -> {
                    r.setRemoteAddr(remote);
                    return r;
                });
        if (forwardedFor != null) request.header("X-Forwarded-For", forwardedFor);
        var response = mvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
        UUID product = UUID.fromString(json.readTree(response.getContentAsString()).path("data").path("id").asText());
        return jdbc.queryForObject("SELECT ip_address FROM audit_logs WHERE action = 'PRODUCT_CREATED' AND entity_id = ?", String.class, product);
    }

    @Test
    void theClientBehindATrustedProxyIsRecorded() throws Exception {
        assertThat(create(PROXY, "203.0.113.5")).isEqualTo("203.0.113.5");
        // A client that forges the header itself gets it ignored; a chain keeps the right-most untrusted entry.
        assertThat(create("198.51.100.9", "203.0.113.5")).isEqualTo("198.51.100.9");
        assertThat(create(PROXY, "1.2.3.4, 203.0.113.7")).isEqualTo("203.0.113.7");
        assertThat(create(PROXY, null)).isEqualTo(PROXY);
    }

    @Test
    void aRefreshTokenRecordsTheClientToo() throws Exception {
        String email = UUID.randomUUID() + "@example.invalid";
        fixtures.api("POST", "/api/v1/users", Map.of("email", email, "password", PASSWORD, "fullName", "Address test"), admin.token(), 201);
        var response = mvc.perform(MockMvcRequestBuilders.post("/api/v1/auth/login").contentType("application/json")
                .content(json.writeValueAsString(Map.of("email", email, "password", PASSWORD)))
                .header("X-Forwarded-For", "203.0.113.9")
                .with(r -> {
                    r.setRemoteAddr(PROXY);
                    return r;
                })).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT ip_address FROM refresh_tokens ORDER BY created_at DESC LIMIT 1", String.class)).isEqualTo("203.0.113.9");
    }
}
