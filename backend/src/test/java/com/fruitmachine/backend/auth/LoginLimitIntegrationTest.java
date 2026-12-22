package com.fruitmachine.backend.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.auth.service.LoginAttemptLimiter;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Issue #160 (B3): failed logins are limited per email and per client address, without locking accounts. */
@ExtendWith(OutputCaptureExtension.class)
class LoginLimitIntegrationTest extends AbstractWebhookIntegrationTest {
    static final String WRONG = "Wrong-passphrase-160!";

    @Autowired LoginAttemptLimiter attempts;

    @BeforeEach
    @AfterEach
    void clean() {
        attempts.reset();
    }

    String account() throws Exception {
        String email = UUID.randomUUID() + "@example.invalid";
        fixtures.api("POST", "/api/v1/users", Map.of("email", email, "password", PASSWORD, "fullName", "Limit test"), admin.token(), 201);
        return email;
    }

    MockHttpServletResponse login(String email, String password, String address) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType("application/json")
                        .content(json.writeValueAsString(Map.of("email", email, "password", password)))
                        .with(r -> { r.setRemoteAddr(address); return r; }))
                .andReturn().getResponse();
    }

    JsonNode body(MockHttpServletResponse response) throws Exception {
        return json.readTree(response.getContentAsString());
    }

    @Test
    void fiveWrongPasswordsBlockTheEmailForFifteenMinutes(CapturedOutput output) throws Exception {
        String email = account();
        for (int i = 0; i < 5; i++) assertThat(login(email, WRONG, "10.0.0.1").getStatus()).isEqualTo(401);
        // The sixth login is refused before the password is checked, even with the right one, and from another address.
        MockHttpServletResponse refused = login(email, PASSWORD, "10.0.0.2");
        assertThat(refused.getStatus()).isEqualTo(429);
        assertThat(body(refused).path("code").asText()).isEqualTo("TOO_MANY_ATTEMPTS");
        assertThat(Long.parseLong(refused.getHeader("Retry-After"))).isBetween(890L, 900L);
        assertThat(body(refused).path("params").path("retryAfterSeconds").asLong()).isBetween(890L, 900L);
        // The case and spaces of the email do not matter.
        assertThat(login("  " + email.toUpperCase() + " ", PASSWORD, "10.0.0.3").getStatus()).isEqualTo(429);
        UUID user = jdbc.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, email);
        assertThat(jdbc.queryForObject("SELECT status FROM users WHERE id = ?", String.class, user)).as("never LOCKED by attempts").isEqualTo("ACTIVE");
        assertThat(jdbc.queryForList("SELECT new_value->>'reason' FROM audit_logs WHERE action = 'LOGIN_FAILED' AND entity_id = ?", String.class, user))
                .containsOnly("WRONG_PASSWORD", "TOO_MANY_ATTEMPTS").filteredOn("TOO_MANY_ATTEMPTS"::equals).hasSize(1);

        clock.advance(Duration.ofMinutes(15).plusSeconds(1));
        assertThat(login(email, PASSWORD, "10.0.0.1").getStatus()).isEqualTo(200);
        assertThat(output.getAll()).doesNotContain(PASSWORD, WRONG, email);
    }

    @Test
    void anUnknownEmailGetsTheSameAnswerAndOneAddressIsLimitedAcrossEmails() throws Exception {
        String unknown = "nobody-" + UUID.randomUUID() + "@example.invalid";
        for (int i = 0; i < 5; i++) assertThat(login(unknown, WRONG, "10.0.1.1").getStatus()).isEqualTo(401);
        assertThat(body(login(unknown, WRONG, "10.0.1.1")).path("code").asText()).isEqualTo("TOO_MANY_ATTEMPTS");

        // 20 failures from one address over different emails.
        for (int i = 0; i < 20; i++) assertThat(login("x" + i + "-" + UUID.randomUUID() + "@example.invalid", WRONG, "10.0.2.2").getStatus()).isEqualTo(401);
        String email = account();
        assertThat(login(email, PASSWORD, "10.0.2.2").getStatus()).as("the address is blocked").isEqualTo(429);
        assertThat(login(email, PASSWORD, "10.0.2.3").getStatus()).as("another address is not").isEqualTo(200);
    }

    @Test
    void aSuccessfulLoginClearsTheEmailWindow() throws Exception {
        String email = account();
        for (int i = 0; i < 4; i++) login(email, WRONG, "10.0.3.1");
        assertThat(login(email, PASSWORD, "10.0.3.1").getStatus()).isEqualTo(200);
        for (int i = 0; i < 4; i++) assertThat(login(email, WRONG, "10.0.3.1").getStatus()).isEqualTo(401);
        assertThat(login(email, PASSWORD, "10.0.3.1").getStatus()).as("four new failures only").isEqualTo(200);
    }
}
