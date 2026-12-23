package com.fruitmachine.backend.realtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.auth.service.RefreshTokenService;
import com.fruitmachine.backend.realtime.websocket.RealtimeSessions;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import static org.assertj.core.api.Assertions.assertThat;

/** Issues #200, #202: a new login ends the older sessions of the account, whatever its role: access token, refresh token and realtime connections. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.config.import=", "app.realtime.enabled=true",
        "app.realtime.allowed-origins=" + RealtimeClient.ORIGIN})
@ExtendWith(OutputCaptureExtension.class)
class SingleSessionIntegrationTest extends AbstractWebhookIntegrationTest {
    private static final String NEW_PASSWORD = "Another-test-passphrase-200!";

    @LocalServerPort int port;
    @Autowired RealtimeSessions connections;
    @Value("${security.jwt.secret}") String secret;
    private final List<RealtimeClient> clients = new ArrayList<>();

    record Account(UUID id, String email) { }

    record Session(String access, String refresh) {
        static Session of(JsonNode body) {
            return new Session(body.path("data").path("accessToken").asText(), body.path("data").path("refreshToken").asText());
        }

        String sid() throws Exception {
            return SignedJWT.parse(access).getJWTClaimsSet().getStringClaim("sid");
        }
    }

    @AfterEach
    void disconnect() {
        clients.forEach(RealtimeClient::close);
        RealtimeClient.waitUntil(() -> connections.count() == 0, Duration.ofSeconds(10), () -> connections.count() + " connection(s) left");
    }

    private Account staffAccount() throws Exception {
        String email = UUID.randomUUID() + "@example.invalid";
        var created = fixtures.api("POST", "/api/v1/users", Map.of("email", email, "password", PASSWORD, "fullName", "Session test"), admin.token(), 201);
        return new Account(UUID.fromString(created.path("id").asText()), email);
    }

    private Account adminAccount() throws Exception {
        var account = staffAccount();
        jdbc.update("INSERT INTO user_roles (user_id, role_id) SELECT ?, id FROM roles WHERE name = 'ADMIN'", account.id());
        return account;
    }

    private Account account(String role) throws Exception {
        return role.equals("ADMIN") ? adminAccount() : staffAccount();
    }

    private Session login(Account account) throws Exception {
        return Session.of(fixtures.response("POST", "/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD), null, 200));
    }

    private MockHttpServletResponse send(String path, Map<String, Object> body) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.post(path).contentType("application/json").content(json.writeValueAsString(body))).andReturn().getResponse();
    }

    private Session refreshed(Session session) throws Exception {
        return Session.of(fixtures.response("POST", "/api/v1/auth/refresh", Map.of("refreshToken", session.refresh()), null, 200));
    }

    private String refreshCode(Session session) throws Exception {
        return fixtures.response("POST", "/api/v1/auth/refresh", Map.of("refreshToken", session.refresh()), null, 401).path("code").asText();
    }

    /** "OK", or the code of the 401. */
    private String use(String access) throws Exception {
        var response = mvc.perform(MockMvcRequestBuilders.get("/api/v1/auth/me").header("Authorization", "Bearer " + access)).andReturn().getResponse();
        return response.getStatus() == 200 ? "OK" : json.readTree(response.getContentAsString()).path("code").asText();
    }

    private List<String> revocations(Account account) {
        return jdbc.queryForList("SELECT (new_value ->> 'reason') || ' ' || (new_value ->> 'familyId') || ' ' || coalesce(user_id::text, '-') FROM audit_logs"
                + " WHERE entity_id = ? AND action = 'SESSION_REVOKED'", String.class, account.id());
    }

    private RealtimeClient connect(String access) {
        return keep(RealtimeClient.ready(port, access));
    }

    private RealtimeClient keep(RealtimeClient client) {
        clients.add(client);
        return client;
    }

    private static <T> List<T> together(Callable<T> first, Callable<T> second) throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> {
                barrier.await();
                return first.call();
            });
            var b = pool.submit(() -> {
                barrier.await();
                return second.call();
            });
            return List.of(a.get(), b.get());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "STAFF"})
    void aNewLoginEndsTheOlderSessionAtOnce(String role, CapturedOutput output) throws Exception {
        var account = account(role);
        var other = account(role);
        var stranger = login(other);
        var a = login(account);
        assertThat(use(a.access())).isEqualTo("OK");
        // A wrong password ends nothing.
        assertThat(send("/api/v1/auth/login", Map.of("email", account.email(), "password", "Wrong-passphrase-123!")).getStatus()).isEqualTo(401);
        assertThat(use(a.access())).isEqualTo("OK");

        var b = login(account);
        assertThat(use(a.access())).isEqualTo("SESSION_REPLACED");
        assertThat(refreshCode(a)).isEqualTo("SESSION_REPLACED");
        assertThat(use(b.access())).isEqualTo("OK");
        assertThat(use(stranger.access())).as("another user").isEqualTo("OK");
        assertThat(revocations(account)).containsExactly("SIGNED_IN_ELSEWHERE " + a.sid() + " " + account.id());

        var next = refreshed(b);
        assertThat(next.sid()).isEqualTo(b.sid()).isNotEqualTo(a.sid());
        assertThat(use(next.access())).isEqualTo("OK");
        // Logging out of a session that was replaced changes nothing.
        assertThat(send("/api/v1/auth/logout", Map.of("refreshToken", a.refresh())).getStatus()).isEqualTo(204);
        assertThat(use(a.access())).isEqualTo("SESSION_REPLACED");
        assertThat(use(next.access())).isEqualTo("OK");
        // A public path ignores the token.
        assertThat(mvc.perform(MockMvcRequestBuilders.get("/api/v1/public/report-forms/unknown").header("Authorization", "Bearer " + a.access()))
                .andReturn().getResponse().getStatus()).isNotEqualTo(401);
        // The third login ends only the second session.
        var c = login(account);
        assertThat(revocations(account)).hasSize(2);
        assertThat(output.getAll()).doesNotContain(a.access(), a.refresh(), a.sid(), b.access(), b.refresh(), c.access(), c.refresh());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "STAFF"})
    void aReplacedSessionIsNoReuseWhateverTokenIsSent(String role) throws Exception {
        var account = account(role);
        var used = login(account);
        var newest = refreshed(used);
        login(account);
        // Within the grace window of the used token, and after it.
        assertThat(refreshCode(used)).isEqualTo("SESSION_REPLACED");
        clock.advance(Duration.ofSeconds(61));
        assertThat(refreshCode(used)).isEqualTo("SESSION_REPLACED");
        assertThat(refreshCode(newest)).isEqualTo("SESSION_REPLACED");

        // A refresh that ran meanwhile left a token that is not revoked: the session is over all the same, and is not ended twice.
        String stray = "s".repeat(42) + "1";
        String unique = UUID.randomUUID().toString().replace("-", "") + stray.substring(32);
        jdbc.update("INSERT INTO refresh_tokens (id, user_id, family_id, token_hash, expires_at, created_at) VALUES (gen_random_uuid(), ?, ?, ?, now() + interval '7 days', now())",
                account.id(), UUID.fromString(used.sid()), RefreshTokenService.hash(unique));
        assertThat(refreshCode(new Session(null, unique))).isEqualTo("SESSION_REPLACED");
        assertThat(send("/api/v1/auth/logout", Map.of("refreshToken", unique)).getStatus()).isEqualTo(204);
        assertThat(use(newest.access())).isEqualTo("SESSION_REPLACED");
        login(account);
        assertThat(revocations(account)).hasSize(2).allMatch(row -> row.startsWith("SIGNED_IN_ELSEWHERE"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE entity_id = ? AND action = 'LOGOUT'", Long.class, account.id())).isZero();
        clock.reset();
    }

    @Test
    void refreshingWhileSomebodySignsInNeverKeepsTheOldSession() throws Exception {
        var account = adminAccount();
        for (int round = 0; round < 12; round++) {
            var old = login(account);
            // Every third round the token was used before: the refresh locks it and its successor.
            if (round % 3 == 0) refreshed(old);
            var answers = together(() -> send("/api/v1/auth/refresh", Map.of("refreshToken", old.refresh())),
                    () -> send("/api/v1/auth/login", Map.of("email", account.email(), "password", PASSWORD)));
            assertThat(answers.get(0).getStatus()).as(answers.get(0).getContentAsString()).isIn(200, 401);
            assertThat(answers.get(1).getStatus()).as(answers.get(1).getContentAsString()).isEqualTo(200);
            if (answers.get(0).getStatus() == 200) {
                var late = Session.of(json.readTree(answers.get(0).getContentAsString()));
                assertThat(use(late.access())).isEqualTo("SESSION_REPLACED");
                assertThat(refreshCode(late)).isEqualTo("SESSION_REPLACED");
            }
            assertThat(use(old.access())).isEqualTo("SESSION_REPLACED");
            assertThat(use(Session.of(json.readTree(answers.get(1).getContentAsString())).access())).isEqualTo("OK");
        }
        assertThat(revocations(account)).doesNotHaveDuplicates().allMatch(row -> row.startsWith("SIGNED_IN_ELSEWHERE"));
    }

    @Test
    void ofTwoLoginsAtOnceExactlyOneSessionIsLeft() throws Exception {
        var account = adminAccount();
        for (int round = 0; round < 8; round++) {
            var sessions = together(() -> login(account), () -> login(account));
            var results = new ArrayList<String>();
            for (var session : sessions) results.add(use(session.access()));
            assertThat(results).containsExactlyInAnyOrder("OK", "SESSION_REPLACED");
        }
    }

    @Test
    void aLogoutRefusesTheAccessTokensOfItsSessionOnly() throws Exception {
        var account = staffAccount();
        var b = login(staffAccount());
        var a = login(account);
        var a2 = refreshed(a);
        assertThat(use(a2.access())).isEqualTo("OK");
        assertThat(revocations(account)).isEmpty();

        assertThat(send("/api/v1/auth/logout", Map.of("refreshToken", a2.refresh())).getStatus()).isEqualTo(204);
        assertThat(use(a.access())).isEqualTo("UNAUTHORIZED");
        assertThat(use(a2.access())).isEqualTo("UNAUTHORIZED");
        assertThat(refreshCode(a2)).isEqualTo("INVALID_REFRESH_TOKEN");
        assertThat(use(b.access())).isEqualTo("OK");
    }

    @Test
    void workInProgressGoesOnAtTheNewPlace() throws Exception {
        var worker = staffAccount();
        var a = login(worker);
        UUID machine = fixtures.machine(admin.token());
        String order = fixtures.api("POST", "/api/v1/work-orders", Map.of("type", "MAINTENANCE", "machineId", machine, "title", "Lau máy", "assigneeId", worker.id()),
                admin.token(), 201).path("id").asText();
        fixtures.startWork(order, a.access());
        var b = login(worker);
        assertThat(use(a.access())).isEqualTo("SESSION_REPLACED");
        var row = jdbc.queryForMap("SELECT status, assignee_id FROM work_orders WHERE id = ?", UUID.fromString(order));
        assertThat(row).containsEntry("status", "IN_PROGRESS").containsEntry("assignee_id", worker.id());
        assertThat(fixtures.finishWork(order, "Xong", b.access()).path("status").asText()).isEqualTo("DONE");
    }

    @Test
    void changingThePasswordKeepsTheNewPair() throws Exception {
        var account = adminAccount();
        var before = login(account);
        clock.advance(Duration.ofSeconds(2));
        var pair = Session.of(fixtures.response("POST", "/api/v1/auth/change-password",
                Map.of("currentPassword", PASSWORD, "newPassword", NEW_PASSWORD, "confirmNewPassword", NEW_PASSWORD), before.access(), 200));
        assertThat(use(pair.access())).isEqualTo("OK");
        assertThat(use(refreshed(pair).access())).isEqualTo("OK");
        assertThat(use(before.access())).isEqualTo("UNAUTHORIZED");
        assertThat(refreshCode(before)).isEqualTo("INVALID_REFRESH_TOKEN");
        clock.reset();
    }

    @Test
    void aTokenOfBeforeThisReleaseLivesUntilItExpiresAndABadSessionIdIsRefused() throws Exception {
        var account = adminAccount();
        var session = login(account);
        var claims = SignedJWT.parse(session.access()).getJWTClaimsSet();
        String without = sign(new JWTClaimsSet.Builder(claims).claim("sid", null).build());
        assertThat(SignedJWT.parse(without).getJWTClaimsSet().getClaims()).doesNotContainKey("sid");
        login(account);
        assertThat(use(without)).isEqualTo("OK");
        RealtimeClient legacy = connect(without);
        login(account);
        assertThat(use(sign(new JWTClaimsSet.Builder(claims).claim("sid", "nonsense").build()))).isEqualTo("UNAUTHORIZED");
        RealtimeClient.pause(300);
        assertThat(legacy.isOpen()).isTrue();
        clock.advance(Duration.ofMinutes(16));
        assertThat(use(without)).isEqualTo("UNAUTHORIZED");
        assertThat(legacy.closeStatus()).isEqualTo("4401 UNAUTHENTICATED");
        clock.reset();
    }

    private String sign(JWTClaimsSet claims) throws Exception {
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(Base64.getDecoder().decode(secret)));
        return jwt.serialize();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "STAFF"})
    void theRealtimeConnectionsOfTheOlderSessionAreClosedWithTheirReason(String role) throws Exception {
        Shop shop = shop(1);
        var account = account(role);
        var a = login(account);
        RealtimeClient tab = connect(a.access()), otherTab = connect(a.access()), someoneElse = connect(login(adminAccount()).access()),
                kiosk = keep(RealtimeClient.readyKiosk(port, shop.key()));
        var b = login(account);
        assertThat(tab.closeStatus()).isEqualTo("4401 SESSION_REPLACED");
        assertThat(otherTab.closeStatus()).isEqualTo("4401 SESSION_REPLACED");
        assertThat(keep(RealtimeClient.open(port)).auth(a.access()).closeStatus()).isEqualTo("4401 SESSION_REPLACED");
        assertThat(keep(RealtimeClient.open(port)).auth("not.a.token").closeStatus()).isEqualTo("4401 UNAUTHENTICATED");

        RealtimeClient current = connect(b.access());
        // A new token of the same session on the same connection.
        current.auth(refreshed(b).access());
        RealtimeClient.waitUntil(() -> current.received.stream().filter(m -> m.path("type").asText().equals("READY")).count() == 2, Duration.ofSeconds(2),
                () -> "no second READY");
        RealtimeClient.pause(300);
        assertThat(current.isOpen()).isTrue();
        assertThat(someoneElse.isOpen()).isTrue();
        assertThat(kiosk.isOpen()).isTrue();
        kioskCall("GET", "/api/v1/kiosk/me", shop.key(), null);
        login(account);
        assertThat(current.closeStatus()).isEqualTo("4401 SESSION_REPLACED");
    }
}
