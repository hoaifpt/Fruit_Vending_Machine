package com.fruitmachine.backend.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.auth.job.RefreshTokenPurgeJob;
import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import static org.assertj.core.api.Assertions.assertThat;

/** Issue #141: refresh tokens (rotation, reuse detection, session end, logout) and changing one's own password. */
@ExtendWith(OutputCaptureExtension.class)
class AuthSessionIntegrationTest extends AbstractWebhookIntegrationTest {
    static final String NEW_PASSWORD = "Another-test-passphrase-141!";

    @Autowired SlidingWindowRateLimiter limiter;
    @Autowired RefreshTokenPurgeJob purge;

    record Account(UUID id, String email) { }

    @BeforeEach
    void clean() {
        limiter.reset();
    }

    Account account() throws Exception {
        String email = UUID.randomUUID() + "@example.invalid";
        var created = fixtures.api("POST", "/api/v1/users", Map.of("email", email, "password", PASSWORD, "fullName", "Session test"), admin.token(), 201);
        return new Account(UUID.fromString(created.path("id").asText()), email);
    }

    JsonNode login(Account account, String password, int expected) throws Exception {
        return fixtures.response("POST", "/api/v1/auth/login", Map.of("email", account.email(), "password", password), null, expected);
    }

    JsonNode refresh(String token, int expected) throws Exception {
        return fixtures.response("POST", "/api/v1/auth/refresh", Map.of("refreshToken", token), null, expected);
    }

    int me(String accessToken) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/auth/me")
                .header("Authorization", "Bearer " + accessToken)).andReturn().getResponse().getStatus();
    }

    JsonNode change(String accessToken, String current, String next, String confirm, int expected) throws Exception {
        return fixtures.response("POST", "/api/v1/auth/change-password", Map.of("currentPassword", current, "newPassword", next, "confirmNewPassword", confirm),
                accessToken, expected);
    }

    /** A second session, as accounts may still have from before issue #202: a login ends the older ones since. */
    void reopen(JsonNode session) {
        jdbc.update("UPDATE refresh_tokens SET revoked_at = NULL, revoke_reason = NULL WHERE token_hash = ? AND revoke_reason = 'SIGNED_IN_ELSEWHERE'",
                com.fruitmachine.backend.auth.service.RefreshTokenService.hash(session.path("refreshToken").asText()));
    }

    String code(JsonNode error) {
        return error.path("message").asText().split(":")[0];
    }

    @Test
    void theSchemaStoresHashesOnly() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_name = 'refresh_tokens' AND column_name = 'token_hash'", Long.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_name = 'users' AND column_name = 'password_changed_at'", Long.class))
                .isEqualTo(1);
    }

    @Test
    void loginGivesAShortAccessTokenAndARefreshTokenThatRotates(CapturedOutput output) throws Exception {
        var account = account();
        var first = login(account, PASSWORD, 200).path("data");
        assertThat(first.path("expiresIn").asLong()).isEqualTo(900);
        String refresh1 = first.path("refreshToken").asText();
        assertThat(refresh1).matches("[A-Za-z0-9_-]{43}");
        Instant sessionEnd = Instant.parse(first.path("refreshExpiresAt").asText());
        assertThat(Duration.between(clock.instant(), sessionEnd)).isBetween(Duration.ofDays(7).minusMinutes(1), Duration.ofDays(7).plusMinutes(1));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE token_hash = ?", Long.class, refresh1)).as("never stored in clear").isZero();

        // The access token lasts 15 minutes.
        String access1 = first.path("accessToken").asText();
        assertThat(me(access1)).isEqualTo(200);
        clock.advance(Duration.ofMinutes(16));
        assertThat(me(access1)).isEqualTo(401);

        // Refresh: a new pair, the old refresh token used, the session end unchanged.
        var second = refresh(refresh1, 200).path("data");
        String refresh2 = second.path("refreshToken").asText();
        assertThat(refresh2).isNotEqualTo(refresh1);
        assertThat(Instant.parse(second.path("refreshExpiresAt").asText())).isEqualTo(sessionEnd);
        assertThat(me(second.path("accessToken").asText())).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ? AND used_at IS NOT NULL", Long.class, account.id())).isEqualTo(1);

        // A used refresh token presented again after the grace window (issue #155: 60 s) ends the session: the newest one stops working too.
        clock.advance(Duration.ofSeconds(61));
        assertThat(code(refresh(refresh1, 401))).isEqualTo("INVALID_REFRESH_TOKEN");
        assertThat(code(refresh(refresh2, 401))).isEqualTo("INVALID_REFRESH_TOKEN");
        assertThat(jdbc.queryForList("SELECT DISTINCT revoke_reason FROM refresh_tokens WHERE user_id = ?", String.class, account.id())).containsExactly("REUSE_DETECTED");

        // A session ends 7 days after its login, whatever the activity.
        var later = login(account, PASSWORD, 200).path("data");
        String token = refresh(later.path("refreshToken").asText(), 200).path("data").path("refreshToken").asText();
        clock.advance(Duration.ofDays(7).plusMinutes(1));
        assertThat(code(refresh(token, 401))).isEqualTo("REFRESH_TOKEN_EXPIRED");
        assertThat(code(refresh("x".repeat(43), 401))).isEqualTo("INVALID_REFRESH_TOKEN");

        // The daily job deletes tokens of sessions that ended more than 30 days ago.
        clock.advance(Duration.ofDays(31));
        assertThat(purge.purge(clock.instant())).isPositive();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ?", Long.class, account.id())).isZero();

        assertThat(output.getAll()).doesNotContain(refresh1, refresh2, token, access1, PASSWORD);
    }

    @Test
    void lockedUsersAndLogoutEndTheSession() throws Exception {
        var account = account();
        var locked = login(account, PASSWORD, 200).path("data");
        jdbc.update("UPDATE users SET status = 'LOCKED' WHERE id = ?", account.id());
        assertThat(code(refresh(locked.path("refreshToken").asText(), 401))).isEqualTo("INVALID_REFRESH_TOKEN");
        assertThat(jdbc.queryForList("SELECT DISTINCT revoke_reason FROM refresh_tokens WHERE user_id = ?", String.class, account.id()))
                .containsExactly("ACCOUNT_UNAVAILABLE");
        jdbc.update("UPDATE users SET status = 'ACTIVE' WHERE id = ?", account.id());

        String token = login(account, PASSWORD, 200).path("data").path("refreshToken").asText();
        fixtures.response("POST", "/api/v1/auth/logout", Map.of("refreshToken", token), null, 204);
        fixtures.response("POST", "/api/v1/auth/logout", Map.of("refreshToken", token), null, 204);
        fixtures.response("POST", "/api/v1/auth/logout", Map.of("refreshToken", "unknown-token"), null, 204);
        assertThat(code(refresh(token, 401))).isEqualTo("INVALID_REFRESH_TOKEN");
        fixtures.response("POST", "/api/v1/auth/logout", Map.of(), null, 400);
    }

    @Test
    void changingThePasswordSignsOutEveryOtherSession(CapturedOutput output) throws Exception {
        var account = account();
        var other = login(account, PASSWORD, 200).path("data");
        var here = login(account, PASSWORD, 200).path("data");
        reopen(other);
        assertThat(me(other.path("accessToken").asText())).isEqualTo(200);
        String access = here.path("accessToken").asText();

        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(change(access, "Wrong-passphrase-123!", NEW_PASSWORD, NEW_PASSWORD, 400)).has("currentPassword")).isTrue();
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(change(access, PASSWORD, NEW_PASSWORD, NEW_PASSWORD + "x", 400)).has("confirmNewPassword")).isTrue();
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(change(access, PASSWORD, PASSWORD, PASSWORD, 400)).has("newPassword")).isTrue();
        assertThat(com.fruitmachine.backend.support.ErrorBodies.byField(change(access, PASSWORD, "short", "short", 400)).has("newPassword")).isTrue();
        fixtures.response("POST", "/api/v1/auth/change-password", Map.of("currentPassword", PASSWORD), null, 401);

        // The second the change lands in must not be the one the old tokens were issued in.
        clock.advance(Duration.ofSeconds(2));
        var changed = change(access, PASSWORD, NEW_PASSWORD, NEW_PASSWORD, 200).path("data");
        assertThat(me(changed.path("accessToken").asText())).isEqualTo(200);
        assertThat(refresh(changed.path("refreshToken").asText(), 200).path("data").path("refreshToken").asText()).isNotBlank();
        assertThat(me(access)).as("old access token").isEqualTo(401);
        assertThat(me(other.path("accessToken").asText())).as("another device").isEqualTo(401);
        assertThat(code(refresh(other.path("refreshToken").asText(), 401))).isEqualTo("INVALID_REFRESH_TOKEN");
        login(account, PASSWORD, 401);
        login(account, NEW_PASSWORD, 200);

        var audit = jdbc.queryForMap("SELECT user_id, old_value::text AS b, new_value::text AS a FROM audit_logs WHERE action = 'PASSWORD_CHANGED' AND entity_id = ?",
                account.id());
        assertThat(audit.get("user_id")).isEqualTo(account.id());
        assertThat(String.valueOf(audit.get("a")) + audit.get("b")).doesNotContain(PASSWORD, NEW_PASSWORD, changed.path("refreshToken").asText());
        assertThat(output.getAll()).doesNotContain(PASSWORD, NEW_PASSWORD, changed.path("refreshToken").asText(), changed.path("accessToken").asText());
    }

    @Test
    void theSixthWrongCurrentPasswordWithinFifteenMinutesIs429() throws Exception {
        var account = account();
        String access = login(account, PASSWORD, 200).path("data").path("accessToken").asText();
        for (int i = 0; i < 5; i++) change(access, "Wrong-passphrase-123!", NEW_PASSWORD, NEW_PASSWORD, 400);
        assertThat(code(change(access, "Wrong-passphrase-123!", NEW_PASSWORD, NEW_PASSWORD, 429))).isEqualTo("TOO_MANY_ATTEMPTS");
        assertThat(code(change(access, PASSWORD, NEW_PASSWORD, NEW_PASSWORD, 429))).as("blocked for the window").isEqualTo("TOO_MANY_ATTEMPTS");
        // Another user is not blocked.
        var someoneElse = account();
        change(login(someoneElse, PASSWORD, 200).path("data").path("accessToken").asText(), "Wrong-passphrase-123!", NEW_PASSWORD, NEW_PASSWORD, 400);
    }

    // ---- issue #147: codes on the auth errors, and no secret in their params ----

    @Test
    void authErrorsCarryCodesAndNoSecret(CapturedOutput output) throws Exception {
        var account = account();
        var session = login(account, PASSWORD, 200).path("data");
        String access = session.path("accessToken").asText(), refreshToken = session.path("refreshToken").asText();
        String fakeToken = "not-a-real-refresh-token-" + UUID.randomUUID();
        List<JsonNode> errors = new java.util.ArrayList<>();

        JsonNode wrongLogin = login(account, "Wrong-passphrase-123!", 401);
        assertThat(wrongLogin.path("code").asText()).isEqualTo("INVALID_CREDENTIALS");
        errors.add(wrongLogin);
        JsonNode badRefresh = refresh(fakeToken, 401);
        assertThat(badRefresh.path("code").asText()).isEqualTo("INVALID_REFRESH_TOKEN");
        errors.add(badRefresh);
        Map<String, String> fieldCodes = Map.of("currentPassword", "CURRENT_PASSWORD_WRONG", "confirmNewPassword", "PASSWORD_MISMATCH");
        JsonNode wrongCurrent = change(access, "Wrong-passphrase-123!", NEW_PASSWORD, NEW_PASSWORD, 400);
        JsonNode mismatch = change(access, PASSWORD, NEW_PASSWORD, NEW_PASSWORD + "x", 400);
        JsonNode unchanged = change(access, PASSWORD, PASSWORD, PASSWORD, 400);
        JsonNode weak = change(access, PASSWORD, "short", "short", 400);
        assertThat(com.fruitmachine.backend.support.ErrorBodies.field(wrongCurrent, "currentPassword").path("code").asText()).isEqualTo(fieldCodes.get("currentPassword"));
        assertThat(com.fruitmachine.backend.support.ErrorBodies.field(mismatch, "confirmNewPassword").path("code").asText()).isEqualTo(fieldCodes.get("confirmNewPassword"));
        assertThat(com.fruitmachine.backend.support.ErrorBodies.field(unchanged, "newPassword").path("code").asText()).isEqualTo("PASSWORD_UNCHANGED");
        JsonNode policy = com.fruitmachine.backend.support.ErrorBodies.field(weak, "newPassword");
        assertThat(policy.path("code").asText()).isEqualTo("PASSWORD_POLICY");
        assertThat(policy.path("params").path("maxBytes").asInt()).isEqualTo(72);
        assertThat(policy.path("params").path("minLength").asInt()).isPositive();
        errors.addAll(List.of(wrongCurrent, mismatch, unchanged, weak));
        JsonNode badReset = fixtures.response("POST", "/api/v1/auth/reset-password", Map.of("token", fakeToken, "newPassword", NEW_PASSWORD,
                "confirmNewPassword", NEW_PASSWORD), null, 400);
        assertThat(badReset.path("code").asText()).isEqualTo("INVALID_RESET_TOKEN");
        errors.add(badReset);
        // An unknown field on a public endpoint (login keeps ignoring unknown fields, as before).
        JsonNode unknown = fixtures.response("POST", "/api/v1/auth/refresh", Map.of("refreshToken", fakeToken, "extra", PASSWORD), null, 400);
        assertThat(unknown.path("code").asText()).isEqualTo("UNKNOWN_FIELD");
        errors.add(unknown);

        for (JsonNode error : errors) {
            String exposed = error.path("params").toString() + error.path("fieldErrors").toString();
            assertThat(exposed).as(error.toString()).doesNotContain(PASSWORD, NEW_PASSWORD, "Wrong-passphrase-123!", account.email(), fakeToken,
                    access, refreshToken);
        }
        assertThat(output.getAll()).doesNotContain(PASSWORD, NEW_PASSWORD, fakeToken, access, refreshToken);
    }

    // ---- issue #155: grace window for a refresh token sent twice; session events in the audit log ----

    List<String> audits(UUID user, String action) {
        return jdbc.queryForList("SELECT coalesce(new_value::text, '') FROM audit_logs WHERE entity_type = 'User' AND entity_id = ? AND action = ? ORDER BY created_at",
                String.class, user, action);
    }

    String reason(String token) {
        return jdbc.queryForObject("SELECT revoke_reason FROM refresh_tokens WHERE token_hash = ?", String.class,
                com.fruitmachine.backend.auth.service.RefreshTokenService.hash(token));
    }

    @Test
    void aRefreshSentAgainWithinTheGraceWindowKeepsTheSession(CapturedOutput output) throws Exception {
        var account = account();
        String t = login(account, PASSWORD, 200).path("data").path("refreshToken").asText();
        String s = refresh(t, 200).path("data").path("refreshToken").asText();
        // The answer with S was lost: T again, 30 s later.
        clock.advance(Duration.ofSeconds(30));
        var again = refresh(t, 200).path("data");
        String n = again.path("refreshToken").asText();
        assertThat(n).isNotIn(t, s);
        assertThat(me(again.path("accessToken").asText())).isEqualTo(200);
        assertThat(reason(s)).isEqualTo("SUPERSEDED");
        // S arrives late: refused, the session stays; N goes on.
        assertThat(code(refresh(s, 401))).isEqualTo("INVALID_REFRESH_TOKEN");
        String next = refresh(n, 200).path("data").path("refreshToken").asText();
        assertThat(refresh(next, 200).path("data").path("refreshToken").asText()).isNotBlank();
        assertThat(audits(account.id(), "SESSION_REVOKED")).isEmpty();
        assertThat(output.getAll()).contains("sent again within the grace window").doesNotContain(t, s, n, next);
    }

    @Test
    void aReuseAfterTheWindowOrAfterTheSessionMovedOnEndsTheSession() throws Exception {
        // After the window.
        var account = account();
        String t = login(account, PASSWORD, 200).path("data").path("refreshToken").asText();
        String s = refresh(t, 200).path("data").path("refreshToken").asText();
        clock.advance(Duration.ofSeconds(61));
        assertThat(code(refresh(t, 401))).isEqualTo("INVALID_REFRESH_TOKEN");
        assertThat(code(refresh(s, 401))).isEqualTo("INVALID_REFRESH_TOKEN");
        assertThat(reason(s)).isEqualTo("REUSE_DETECTED");
        assertThat(audits(account.id(), "SESSION_REVOKED")).singleElement().asString().contains("REUSE_DETECTED");

        // Within the window, but S was used already (the session moved on): T is a real reuse.
        var other = account();
        String t2 = login(other, PASSWORD, 200).path("data").path("refreshToken").asText();
        String s2 = refresh(t2, 200).path("data").path("refreshToken").asText();
        String u2 = refresh(s2, 200).path("data").path("refreshToken").asText();
        assertThat(code(refresh(t2, 401))).isEqualTo("INVALID_REFRESH_TOKEN");
        assertThat(code(refresh(u2, 401))).isEqualTo("INVALID_REFRESH_TOKEN");
        assertThat(audits(other.id(), "SESSION_REVOKED")).singleElement().asString().contains("REUSE_DETECTED");
    }

    @Test
    void loginsFailuresLogoutsAndRevocationsAreAudited(CapturedOutput output) throws Exception {
        var account = account();
        var session = login(account, PASSWORD, 200).path("data");
        assertThat(audits(account.id(), "LOGIN")).hasSize(1);
        String actor = jdbc.queryForObject("SELECT user_id::text FROM audit_logs WHERE entity_id = ? AND action = 'LOGIN'", String.class, account.id());
        assertThat(actor).isEqualTo(account.id().toString());

        login(account, "Wrong-passphrase-123!", 401);
        assertThat(audits(account.id(), "LOGIN_FAILED")).singleElement().asString().contains("WRONG_PASSWORD");
        long before = jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE action = 'LOGIN_FAILED'", Long.class);
        String stranger = "nobody-" + UUID.randomUUID() + "@example.invalid";
        fixtures.response("POST", "/api/v1/auth/login", Map.of("email", stranger, "password", PASSWORD), null, 401);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE action = 'LOGIN_FAILED'", Long.class)).as("unknown email").isEqualTo(before);

        fixtures.response("POST", "/api/v1/auth/logout", Map.of("refreshToken", session.path("refreshToken").asText()), null, 204);
        fixtures.response("POST", "/api/v1/auth/logout", Map.of("refreshToken", session.path("refreshToken").asText()), null, 204);
        assertThat(audits(account.id(), "LOGOUT")).as("once").hasSize(1);

        // A locked user: the failed login and the session the backend ends.
        String token = login(account, PASSWORD, 200).path("data").path("refreshToken").asText();
        jdbc.update("UPDATE users SET status = 'LOCKED' WHERE id = ?", account.id());
        login(account, PASSWORD, 401);
        assertThat(audits(account.id(), "LOGIN_FAILED")).last().asString().contains("LOCKED");
        assertThat(code(refresh(token, 401))).isEqualTo("INVALID_REFRESH_TOKEN");
        assertThat(audits(account.id(), "SESSION_REVOKED")).singleElement().asString().contains("ACCOUNT_UNAVAILABLE");
        jdbc.update("UPDATE users SET status = 'ACTIVE' WHERE id = ?", account.id());

        // A password change ends every open session: one row per session.
        var a = login(account, PASSWORD, 200).path("data");
        login(account, PASSWORD, 200);
        reopen(a);
        change(a.path("accessToken").asText(), PASSWORD, NEW_PASSWORD, NEW_PASSWORD, 200);
        assertThat(audits(account.id(), "SESSION_REVOKED").stream().filter(r -> r.contains("PASSWORD_CHANGED"))).hasSize(2);

        String all = String.join(" ", jdbc.queryForList("SELECT coalesce(new_value::text, '') || coalesce(old_value::text, '') FROM audit_logs WHERE entity_id = ?",
                String.class, account.id()));
        assertThat(all).doesNotContain(PASSWORD, NEW_PASSWORD, token, session.path("refreshToken").asText(), stranger)
                .doesNotContain(com.fruitmachine.backend.auth.service.RefreshTokenService.hash(token));
        assertThat(output.getAll()).doesNotContain(PASSWORD, NEW_PASSWORD, token, stranger);
    }
}
