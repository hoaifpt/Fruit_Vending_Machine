package com.fruitmachine.backend.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import static org.assertj.core.api.Assertions.assertThat;

/** Issue #155: JWT_REFRESH_REUSE_GRACE_SECONDS=0 keeps the issue #141 behaviour: any reuse ends the session. */
@TestPropertySource(properties = "security.jwt.refresh-reuse-grace-seconds=0")
class RefreshGraceOffIntegrationTest extends AbstractWebhookIntegrationTest {
    JsonNode refresh(String token, int expected) throws Exception {
        return fixtures.response("POST", "/api/v1/auth/refresh", Map.of("refreshToken", token), null, expected);
    }

    @Test
    void withoutGraceAnImmediateReuseEndsTheSession() throws Exception {
        String email = UUID.randomUUID() + "@example.invalid";
        fixtures.api("POST", "/api/v1/users", Map.of("email", email, "password", PASSWORD, "fullName", "Grace off"), admin.token(), 201);
        String t = fixtures.response("POST", "/api/v1/auth/login", Map.of("email", email, "password", PASSWORD), null, 200)
                .path("data").path("refreshToken").asText();
        String s = refresh(t, 200).path("data").path("refreshToken").asText();
        refresh(t, 401);
        refresh(s, 401);
        assertThat(jdbc.queryForObject("SELECT revoke_reason FROM refresh_tokens WHERE token_hash = ?", String.class,
                com.fruitmachine.backend.auth.service.RefreshTokenService.hash(s))).isEqualTo("REUSE_DETECTED");
    }
}
