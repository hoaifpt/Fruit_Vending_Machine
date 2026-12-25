package com.fruitmachine.backend.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.auth.mail.MailTransport;
import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.mail.MailSendException;
import static org.assertj.core.api.Assertions.assertThat;

/** Issue #143: forgot password through a one-time emailed link. */
@ExtendWith(OutputCaptureExtension.class)
@Import(PasswordResetIntegrationTest.Mails.class)
class PasswordResetIntegrationTest extends AbstractWebhookIntegrationTest {
    static final String NEW_PASSWORD = "Reset-test-passphrase-143!";
    static final Pattern LINK_TOKEN = Pattern.compile("token=([A-Za-z0-9_-]{43})");

    record Sent(String to, String subject, String text, String html) { }

    static class RecordingTransport implements MailTransport {
        final List<Sent> sent = new CopyOnWriteArrayList<>();
        volatile boolean down;

        @Override
        public void send(String to, String subject, String text, String html) {
            if (down) throw new MailSendException("mail server unavailable");
            sent.add(new Sent(to, subject, text, html));
        }
    }

    @TestConfiguration
    static class Mails {
        @Bean
        @Primary
        RecordingTransport recordingTransport() {
            return new RecordingTransport();
        }
    }

    @Autowired RecordingTransport mails;
    @Autowired SlidingWindowRateLimiter limiter;

    record Account(UUID id, String email) { }

    @BeforeEach
    void clean() {
        limiter.reset();
        mails.sent.clear();
        mails.down = false;
    }

    Account account() throws Exception {
        String email = UUID.randomUUID() + "@example.invalid";
        var created = fixtures.api("POST", "/api/v1/users", Map.of("email", email, "password", PASSWORD, "fullName", "Reset test"), admin.token(), 201);
        return new Account(UUID.fromString(created.path("id").asText()), email);
    }

    JsonNode forgot(String email, int expected) throws Exception {
        return fixtures.response("POST", "/api/v1/auth/forgot-password", Map.of("email", email), null, expected);
    }

    List<Sent> mailsTo(String email, String subject, int count) throws Exception {
        Predicate<Sent> match = m -> m.to().equals(email) && m.subject().equals(subject);
        for (int i = 0; i < 100 && mails.sent.stream().filter(match).count() < count; i++) Thread.sleep(50);
        return mails.sent.stream().filter(match).toList();
    }

    String token(Sent mail) {
        var matcher = LINK_TOKEN.matcher(mail.text());
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }

    long rows(UUID user) {
        return jdbc.queryForObject("SELECT count(*) FROM password_reset_tokens WHERE user_id = ?", Long.class, user);
    }

    String code(JsonNode error) {
        return error.path("message").asText().split(":")[0];
    }

    JsonNode reset(String token, String next, String confirm, int expected) throws Exception {
        return fixtures.response("POST", "/api/v1/auth/reset-password", Map.of("token", token, "newPassword", next, "confirmNewPassword", confirm), null, expected);
    }

    @Test
    void theSchemaStoresHashesOnly() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_name = 'password_reset_tokens' AND column_name = 'token_hash'",
                Long.class)).isEqualTo(1);
    }

    @Test
    void aResetLinkSetsANewPasswordEndsEverySessionAndTellsTheUser(CapturedOutput output) throws Exception {
        var account = account();
        var session = fixtures.response("POST", "/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD), null, 200).path("data");

        var accepted = forgot(" " + account.email().toUpperCase() + " ", 202);
        assertThat(accepted.path("message").asText()).isEqualTo("Nếu email đã đăng ký, bạn sẽ nhận được hướng dẫn trong vài phút");
        var first = mailsTo(account.email(), "Đặt lại mật khẩu FreshVend", 1);
        assertThat(first).hasSize(1);
        String firstToken = token(first.getFirst());
        assertThat(rows(account.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM password_reset_tokens WHERE token_hash = ?", Long.class, firstToken)).as("stored hashed").isZero();
        assertThat(first.getFirst().html()).contains("token=" + firstToken).doesNotContain("<img");

        // A second request: the first link stops working, the second one works.
        forgot(account.email(), 202);
        String token = token(mailsTo(account.email(), "Đặt lại mật khẩu FreshVend", 2).get(1));
        assertThat(code(fixtures.response("POST", "/api/v1/auth/reset-password/verify", Map.of("token", firstToken), null, 400))).isEqualTo("INVALID_RESET_TOKEN");
        assertThat(fixtures.api("POST", "/api/v1/auth/reset-password/verify", Map.of("token", token), null, 200).path("expiresAt").asText()).isNotBlank();

        // A wrong form keeps the link usable.
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(reset(token, NEW_PASSWORD, NEW_PASSWORD + "x", 400)).has("confirmNewPassword")).isTrue();
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(reset(token, "short", "short", 400)).has("newPassword")).isTrue();
        fixtures.api("POST", "/api/v1/auth/reset-password/verify", Map.of("token", token), null, 200);

        clock.advance(Duration.ofSeconds(2));
        reset(token, NEW_PASSWORD, NEW_PASSWORD, 204);
        assertThat(mailsTo(account.email(), "Mật khẩu FreshVend đã được đổi", 1)).hasSize(1);
        fixtures.response("POST", "/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD), null, 401);
        fixtures.response("POST", "/api/v1/auth/login", Map.of("email", account.email(), "password", NEW_PASSWORD), null, 200);
        fixtures.response("GET", "/api/v1/auth/me", null, session.path("accessToken").asText(), 401);
        assertThat(code(fixtures.response("POST", "/api/v1/auth/refresh", Map.of("refreshToken", session.path("refreshToken").asText()), null, 401)))
                .isEqualTo("INVALID_REFRESH_TOKEN");
        assertThat(code(reset(token, NEW_PASSWORD + "2", NEW_PASSWORD + "2", 400))).as("used once").isEqualTo("INVALID_RESET_TOKEN");

        var audit = jdbc.queryForMap("SELECT user_id, new_value::text AS a FROM audit_logs WHERE action = 'PASSWORD_RESET' AND entity_id = ?", account.id());
        assertThat(audit.get("user_id")).isEqualTo(account.id());
        assertThat(String.valueOf(audit.get("a"))).doesNotContain(token, NEW_PASSWORD);
        assertThat(output.getAll()).doesNotContain(token, firstToken, account.email(), "token=" + token, NEW_PASSWORD);
    }

    @Test
    void thePasswordBeforeTheResetIsRefusedAndTheLinkStaysUsable() throws Exception {
        var account = account();
        var session = fixtures.response("POST", "/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD), null, 200).path("data");
        forgot(account.email(), 202);
        String token = token(mailsTo(account.email(), "Đặt lại mật khẩu FreshVend", 1).getFirst());

        var refused = reset(token, PASSWORD, PASSWORD, 400);
        assertThat(com.fruitmachine.backend.support.ErrorBodies.field(refused, "newPassword").path("code").asText()).isEqualTo("PASSWORD_UNCHANGED");
        assertThat(refused.toString()).doesNotContain(PASSWORD);
        // Nothing changed: the session, the password and the link still work, nobody is told of a change.
        fixtures.response("GET", "/api/v1/auth/me", null, session.path("accessToken").asText(), 200);
        fixtures.api("POST", "/api/v1/auth/reset-password/verify", Map.of("token", token), null, 200);
        assertThat(count("SELECT count(*) FROM audit_logs WHERE action = 'PASSWORD_RESET' AND entity_id = ?", account.id())).isZero();
        assertThat(mails.sent).noneMatch(mail -> mail.subject().equals("Mật khẩu FreshVend đã được đổi"));

        // Upper and lower case count: another password is accepted with the same link.
        clock.advance(Duration.ofSeconds(2));
        String other = PASSWORD.equals(PASSWORD.toUpperCase()) ? PASSWORD.toLowerCase() : PASSWORD.toUpperCase();
        reset(token, other, other, 204);
        fixtures.response("POST", "/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD), null, 401);
        fixtures.response("POST", "/api/v1/auth/login", Map.of("email", account.email(), "password", other), null, 200);
    }

    @Test
    void onlyTheLastPasswordIsRefusedNotAnOlderOne() throws Exception {
        var account = account();
        forgot(account.email(), 202);
        reset(token(mailsTo(account.email(), "Đặt lại mật khẩu FreshVend", 1).getFirst()), NEW_PASSWORD, NEW_PASSWORD, 204);
        clock.advance(Duration.ofSeconds(2));
        forgot(account.email(), 202);
        String second = token(mailsTo(account.email(), "Đặt lại mật khẩu FreshVend", 2).get(1));
        assertThat(com.fruitmachine.backend.support.ErrorBodies.field(reset(second, NEW_PASSWORD, NEW_PASSWORD, 400), "newPassword").path("code").asText())
                .isEqualTo("PASSWORD_UNCHANGED");
        reset(second, PASSWORD, PASSWORD, 204);
    }

    @Test
    void unknownDisabledAndLockedEmailsGetTheSameAnswerAndNothingElse() throws Exception {
        forgot("nobody-" + UUID.randomUUID() + "@example.invalid", 202);
        for (String status : List.of("INACTIVE", "LOCKED")) {
            var account = account();
            jdbc.update("UPDATE users SET status = ? WHERE id = ?", status, account.id());
            assertThat(forgot(account.email(), 202).path("message").asText()).isEqualTo("Nếu email đã đăng ký, bạn sẽ nhận được hướng dẫn trong vài phút");
            assertThat(rows(account.id())).isZero();
        }
        Thread.sleep(300);
        assertThat(mails.sent).isEmpty();
        fixtures.response("POST", "/api/v1/auth/forgot-password", Map.of("email", "not-an-email"), null, 400);
    }

    @Test
    void anExpiredOrUnknownLinkIsRefused() throws Exception {
        var account = account();
        forgot(account.email(), 202);
        String token = token(mailsTo(account.email(), "Đặt lại mật khẩu FreshVend", 1).getFirst());
        clock.advance(Duration.ofMinutes(16));
        assertThat(code(fixtures.response("POST", "/api/v1/auth/reset-password/verify", Map.of("token", token), null, 400))).isEqualTo("INVALID_RESET_TOKEN");
        assertThat(code(reset(token, NEW_PASSWORD, NEW_PASSWORD, 400))).isEqualTo("INVALID_RESET_TOKEN");
        assertThat(code(fixtures.response("POST", "/api/v1/auth/reset-password/verify", Map.of("token", "x".repeat(43)), null, 400))).isEqualTo("INVALID_RESET_TOKEN");
    }

    @Test
    void requestsAreLimitedPerEmailAndPerClient() throws Exception {
        var account = account();
        for (int i = 0; i < 4; i++) forgot(account.email(), 202);
        assertThat(rows(account.id())).as("3 links an hour; the 4th request creates nothing").isEqualTo(3);
        for (int i = 4; i < 10; i++) forgot("nobody-" + i + "@example.invalid", 202);
        assertThat(code(forgot(account.email(), 429))).isEqualTo("TOO_MANY_REQUESTS");
    }

    @Test
    void aMailServerOutageNeverChangesTheAnswer(CapturedOutput output) throws Exception {
        var account = account();
        mails.down = true;
        forgot(account.email(), 202);
        for (int i = 0; i < 100 && !output.getAll().contains("could not be sent"); i++) Thread.sleep(50);
        assertThat(output.getAll()).contains("Email \"Đặt lại mật khẩu FreshVend\" to user " + account.id() + " could not be sent")
                .doesNotContain(account.email());
        assertThat(rows(account.id())).isEqualTo(1);
    }

    @Test
    void changingThePasswordAlsoTellsTheUser() throws Exception {
        var account = account();
        String access = fixtures.response("POST", "/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD), null, 200).path("data")
                .path("accessToken").asText();
        fixtures.api("POST", "/api/v1/auth/change-password", Map.of("currentPassword", PASSWORD, "newPassword", NEW_PASSWORD, "confirmNewPassword", NEW_PASSWORD),
                access, 200);
        assertThat(mailsTo(account.email(), "Mật khẩu FreshVend đã được đổi", 1)).hasSize(1);
    }
}
