package com.fruitmachine.backend.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.auth.service.LoginAttemptLimiter;
import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import static org.assertj.core.api.Assertions.assertThat;

/** Issue #160 (B2b, BE-8): an Administrator resets another user's password; phones are Vietnamese numbers. */
@ExtendWith(OutputCaptureExtension.class)
@Import(PasswordResetIntegrationTest.Mails.class)
class AdminPasswordResetIntegrationTest extends AbstractWebhookIntegrationTest {
    static final String NEW_PASSWORD = "Changed-after-reset-160!";

    @Autowired PasswordResetIntegrationTest.RecordingTransport mails;
    @Autowired SlidingWindowRateLimiter limiter;
    @Autowired LoginAttemptLimiter attempts;

    record Account(UUID id, String email) { }

    @BeforeEach
    void clean() {
        limiter.reset();
        attempts.reset();
        mails.sent.clear();
        mails.down = false;
    }

    Account account() throws Exception {
        String email = UUID.randomUUID() + "@example.invalid";
        var created = fixtures.api("POST", "/api/v1/users", Map.of("email", email, "password", PASSWORD, "fullName", "Admin reset"), admin.token(), 201);
        return new Account(UUID.fromString(created.path("id").asText()), email);
    }

    JsonNode login(Account account, String password, int expected) throws Exception {
        return fixtures.response("POST", "/api/v1/auth/login", Map.of("email", account.email(), "password", password), null, expected);
    }

    JsonNode reset(UUID user, String method, String token, int expected) throws Exception {
        return fixtures.response("POST", "/api/v1/users/" + user + "/reset-password", Map.of("method", method), token, expected);
    }

    List<PasswordResetIntegrationTest.Sent> mailsTo(String email, String subject, int count) throws Exception {
        Predicate<PasswordResetIntegrationTest.Sent> match = m -> m.to().equals(email) && m.subject().equals(subject);
        for (int i = 0; i < 100 && mails.sent.stream().filter(match).count() < count; i++) Thread.sleep(50);
        return mails.sent.stream().filter(match).toList();
    }

    int me(String access) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/auth/me").header("Authorization", "Bearer " + access))
                .andReturn().getResponse().getStatus();
    }

    @Test
    void anEmailResetSendsADayLongLinkAndEndsTheSessions() throws Exception {
        Account account = account();
        String refresh = login(account, PASSWORD, 200).path("data").path("refreshToken").asText();
        JsonNode sent = reset(account.id(), "EMAIL", admin.token(), 202).path("data");
        assertThat(sent.path("method").asText()).isEqualTo("EMAIL");
        Instant expires = Instant.parse(sent.path("expiresAt").asText());
        assertThat(Duration.between(clock.instant(), expires)).isBetween(Duration.ofHours(24).minusMinutes(1), Duration.ofHours(24).plusMinutes(1));
        var mail = mailsTo(account.email(), "Quản trị viên đã yêu cầu đặt lại mật khẩu", 1);
        assertThat(mail).hasSize(1);
        var matcher = PasswordResetIntegrationTest.LINK_TOKEN.matcher(mail.getFirst().text());
        assertThat(matcher.find()).isTrue();
        String token = matcher.group(1);
        assertThat(jdbc.queryForObject("SELECT issued_by FROM password_reset_tokens WHERE user_id = ?", UUID.class, account.id())).isEqualTo(admin.id());
        // Sessions ended; the password is unchanged until the link is used, which still works after 15 minutes.
        assertThat(fixtures.response("POST", "/api/v1/auth/refresh", Map.of("refreshToken", refresh), null, 401).path("code").asText()).isEqualTo("INVALID_REFRESH_TOKEN");
        login(account, PASSWORD, 200);
        clock.advance(Duration.ofHours(2));
        fixtures.response("POST", "/api/v1/auth/reset-password", Map.of("token", token, "newPassword", NEW_PASSWORD, "confirmNewPassword", NEW_PASSWORD), null, 204);
        login(account, NEW_PASSWORD, 200);
        assertThat(jdbc.queryForList("SELECT new_value->>'method' FROM audit_logs WHERE action = 'USER_PASSWORD_RESET' AND entity_id = ?", String.class, account.id()))
                .containsExactly("EMAIL");
    }

    @Test
    void aTemporaryPasswordMustBeChangedFirst(CapturedOutput output) throws Exception {
        Account account = account();
        JsonNode result = reset(account.id(), "TEMPORARY", admin.token(), 200).path("data");
        String temporary = result.path("temporaryPassword").asText();
        assertThat(temporary).matches("[A-HJ-NP-Za-km-z2-9]{16}");
        login(account, PASSWORD, 401);
        JsonNode session = login(account, temporary, 200).path("data");
        assertThat(session.path("mustChangePassword").asBoolean()).isTrue();
        String access = session.path("accessToken").asText();
        assertThat(me(access)).isEqualTo(200);
        JsonNode me = fixtures.api("GET", "/api/v1/auth/me", null, access, 200);
        assertThat(me.path("mustChangePassword").asBoolean()).isTrue();
        JsonNode blocked = fixtures.response("GET", "/api/v1/products", null, access, 403);
        assertThat(blocked.path("code").asText()).isEqualTo("PASSWORD_CHANGE_REQUIRED");
        assertThat(mailsTo(account.email(), "Mật khẩu của bạn đã được quản trị viên đặt lại", 1)).singleElement()
                .satisfies(m -> assertThat(m.text() + m.html()).doesNotContain(temporary));

        JsonNode changed = fixtures.api("POST", "/api/v1/auth/change-password", Map.of("currentPassword", temporary, "newPassword", NEW_PASSWORD,
                "confirmNewPassword", NEW_PASSWORD), access, 200);
        assertThat(changed.path("mustChangePassword").asBoolean()).isFalse();
        var after = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/products")
                .header("Authorization", "Bearer " + changed.path("accessToken").asText())).andReturn().getResponse();
        assertThat(after.getContentAsString()).doesNotContain("PASSWORD_CHANGE_REQUIRED");
        assertThat(jdbc.queryForObject("SELECT must_change_password FROM users WHERE id = ?", Boolean.class, account.id())).isFalse();

        String audit = String.join(" ", jdbc.queryForList("SELECT coalesce(new_value::text, '') FROM audit_logs WHERE entity_id = ?", String.class, account.id()));
        assertThat(audit).doesNotContain(temporary, NEW_PASSWORD);
        assertThat(output.getAll()).doesNotContain(temporary, NEW_PASSWORD);
    }

    @Test
    void theAdministratorCannotResetTheirOwnPasswordAnInactiveUserOrBeStaff() throws Exception {
        assertThat(reset(admin.id(), "TEMPORARY", admin.token(), 400).path("code").asText()).isEqualTo("SELF_PASSWORD_RESET");
        Account inactive = account();
        jdbc.update("UPDATE users SET status = 'INACTIVE' WHERE id = ?", inactive.id());
        assertThat(reset(inactive.id(), "TEMPORARY", admin.token(), 409).path("code").asText()).isEqualTo("USER_INACTIVE");
        Account locked = account();
        jdbc.update("UPDATE users SET status = 'LOCKED' WHERE id = ?", locked.id());
        reset(locked.id(), "TEMPORARY", admin.token(), 200);
        assertThat(jdbc.queryForObject("SELECT status FROM users WHERE id = ?", String.class, locked.id())).isEqualTo("LOCKED");
        reset(account().id(), "TEMPORARY", staff.token(), 403);
        assertThat(reset(account().id(), "SOMETHING", admin.token(), 400).path("fieldErrors").get(0).path("field").asText()).isEqualTo("method");
    }

    @Test
    void phonesAreVietnameseNumbersStoredAsDigits() throws Exception {
        String base = "/api/v1/users";
        JsonNode bad = fixtures.response("POST", base, Map.of("email", UUID.randomUUID() + "@example.invalid", "password", PASSWORD, "fullName", "Phone",
                "phone", "abc"), admin.token(), 400);
        assertThat(com.fruitmachine.backend.support.ErrorBodies.field(bad, "phone").path("code").asText()).isEqualTo("PATTERN");
        JsonNode spaced = fixtures.api("POST", base, Map.of("email", UUID.randomUUID() + "@example.invalid", "password", PASSWORD, "fullName", "Phone",
                "phone", "090 123 4567"), admin.token(), 201);
        assertThat(spaced.path("phone").asText()).isEqualTo("0901234567");
        UUID id = UUID.fromString(spaced.path("id").asText());
        assertThat(fixtures.api("PUT", base + "/" + id, Map.of("fullName", "Phone", "phone", "+84901234567"), admin.token(), 200).path("phone").asText())
                .isEqualTo("+84901234567");
        assertThat(fixtures.api("PUT", base + "/" + id, Map.of("fullName", "Phone", "phone", "0901.234-567"), admin.token(), 200).path("phone").asText())
                .isEqualTo("0901234567");
        fixtures.response("PUT", base + "/" + id, Map.of("fullName", "Phone", "phone", "12345"), admin.token(), 400);
    }
}
