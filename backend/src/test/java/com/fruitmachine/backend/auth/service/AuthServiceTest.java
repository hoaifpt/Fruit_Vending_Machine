package com.fruitmachine.backend.auth.service;

import com.fruitmachine.backend.audit.service.AuditWriter;
import com.fruitmachine.backend.auth.config.LoginLimitProperties;
import com.fruitmachine.backend.auth.dto.ChangePasswordRequest;
import com.fruitmachine.backend.auth.dto.LoginRequest;
import com.fruitmachine.backend.auth.dto.RefreshTokenRequest;
import com.fruitmachine.backend.auth.entity.RefreshToken;
import com.fruitmachine.backend.auth.repository.RefreshTokenRepository;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.customerreport.ratelimit.TooManyRequestsException;
import com.fruitmachine.backend.common.exception.UnauthorizedException;
import com.fruitmachine.backend.config.properties.PasswordPolicyProperties;
import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.realtime.event.SessionsReplacedEvent;
import com.fruitmachine.backend.security.jwt.JwtService;
import com.fruitmachine.backend.security.user.AuthenticatedUser;
import com.fruitmachine.backend.security.user.CustomUserDetailsService;
import com.fruitmachine.backend.support.UnitMocks;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.user.enums.UserStatus;
import com.fruitmachine.backend.user.repository.UserRepository;
import com.fruitmachine.backend.user.service.AccountCredentialPolicy;
import jakarta.validation.Validation;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** login, refresh and changePassword without Spring and without a database. */
class AuthServiceTest {
    static final Instant NOW = Instant.parse("2026-12-25T03:00:00Z");
    static final String PASSWORD = "Current-passphrase-1", NEW_PASSWORD = "Another-passphrase-2", EMAIL = "staff@example.invalid";
    static final BCryptPasswordEncoder ENCODER = new BCryptPasswordEncoder(4);
    static final String HASH = ENCODER.encode(PASSWORD);

    final UUID userId = UUID.randomUUID(), family = UUID.randomUUID();
    final AuthenticationManager manager = mock(AuthenticationManager.class);
    final JwtService jwt = mock(JwtService.class);
    final UserRepository users = mock(UserRepository.class);
    final RefreshTokenRepository rows = mock(RefreshTokenRepository.class);
    final CustomUserDetailsService details = mock(CustomUserDetailsService.class);
    final AuditWriter audit = mock(AuditWriter.class);
    final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    final SessionAudit sessions = mock(SessionAudit.class);
    final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    AuthService service;

    @BeforeEach
    void build() {
        when(jwt.generateToken(any(), any())).thenReturn("access");
        when(jwt.expirationSeconds()).thenReturn(900L);
        when(jwt.refreshExpirationSeconds()).thenReturn(604_800L);
        when(jwt.refreshReuseGraceSeconds()).thenReturn(60L);
        when(rows.endReasons(any())).thenReturn(Set.of());
        when(rows.revokeFamily(any(), any(), any())).thenReturn(1);
        when(details.loadUserById(userId)).thenReturn(principal(UserStatus.ACTIVE));
        when(audit.clientIp()).thenReturn("203.0.113.7");
        var policy = new AccountCredentialPolicy(Validation.buildDefaultValidatorFactory().getValidator(), new PasswordPolicyProperties(12));
        service = UnitMocks.build(AuthService.class, manager, jwt, users, new RefreshTokenService(rows, jwt, clock, audit), rows, details, ENCODER, policy,
                new SlidingWindowRateLimiter(clock), audit, events, sessions, new LoginAttemptLimiter(clock), new LoginLimitProperties(5, 20, Duration.ofMinutes(15)));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    AuthenticatedUser principal(UserStatus status) {
        return UnitMocks.principal(userId, status, "ROLE_STAFF");
    }

    // ---- login ----

    void accepts() {
        var user = principal(UserStatus.ACTIVE);
        when(manager.authenticate(any())).thenReturn(new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities()));
    }

    @Test
    void aCorrectPasswordOpensASessionOfSevenDays() {
        accepts();
        var answer = service.login(new LoginRequest(EMAIL, PASSWORD));
        assertThat(answer.accessToken()).isEqualTo("access");
        assertThat(answer.refreshToken()).hasSize(43);
        assertThat(answer.refreshExpiresAt()).isEqualTo(NOW.plus(Duration.ofDays(7)));
        verify(sessions).loggedIn(eq(userId), any());
        verify(events, never()).publishEvent(any(Object.class));
    }

    @Test
    void aLoginEndsTheOtherOpenSessionsOfTheAccount() {
        accepts();
        when(rows.openFamilies(userId)).thenReturn(List.of(family));
        service.login(new LoginRequest(EMAIL, PASSWORD));
        verify(rows).revokeFamily(eq(family), eq(RefreshTokenService.SIGNED_IN_ELSEWHERE), any());
        verify(sessions).endedByUser(userId, Set.of(family), RefreshTokenService.SIGNED_IN_ELSEWHERE);
        verify(events).publishEvent(new SessionsReplacedEvent(userId, Set.of(family)));
    }

    @Test
    void aSessionThatEndedByItselfMeanwhileIsNotReportedAgain() {
        accepts();
        when(rows.openFamilies(userId)).thenReturn(List.of(family));
        when(rows.revokeFamily(eq(family), any(), any())).thenReturn(0);
        service.login(new LoginRequest(EMAIL, PASSWORD));
        verify(sessions, never()).endedByUser(any(), any(), any());
        verify(events, never()).publishEvent(any(Object.class));
    }

    static AuthenticationException failure(String cause) {
        return switch (cause) {
            case "LOCKED" -> new LockedException("x");
            case "DISABLED" -> new DisabledException("x");
            default -> new BadCredentialsException("x");
        };
    }

    @ParameterizedTest
    @ValueSource(strings = {"WRONG_PASSWORD", "LOCKED", "DISABLED"})
    void aRefusedLoginOpensNothingAndKeepsItsCause(String cause) {
        when(manager.authenticate(any())).thenThrow(failure(cause));
        assertThatThrownBy(() -> service.login(new LoginRequest(EMAIL, PASSWORD))).isInstanceOf(AuthenticationException.class);
        verify(sessions).loginFailed(EMAIL, cause);
        verify(rows, never()).saveAndFlush(any());
    }

    @Test
    void theSixthAttemptAfterFiveFailuresIsRefusedBeforeThePasswordIsChecked() {
        when(manager.authenticate(any())).thenThrow(new BadCredentialsException("x"));
        for (int i = 0; i < 5; i++) assertThatThrownBy(() -> service.login(new LoginRequest(EMAIL, "wrong"))).isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> service.login(new LoginRequest(EMAIL, PASSWORD))).isInstanceOf(TooManyRequestsException.class).hasMessageStartingWith("TOO_MANY_ATTEMPTS");
        verify(manager, times(5)).authenticate(any());
        verify(sessions).loginFailed(EMAIL, SessionAudit.TOO_MANY_ATTEMPTS);
    }

    @ParameterizedTest
    @CsvSource({"72, true", "73, false"})
    void aPasswordOfAtMostSeventyTwoBytesIsChecked(int bytes, boolean checked) {
        accepts();
        var request = new LoginRequest(EMAIL, "a".repeat(bytes));
        if (checked) assertThat(service.login(request).accessToken()).isEqualTo("access");
        else {
            assertThatThrownBy(() -> service.login(request)).isInstanceOf(BadRequestException.class);
            verify(manager, never()).authenticate(any());
        }
    }

    // ---- refresh ----

    RefreshToken row(Instant expiresAt) {
        var row = new RefreshToken();
        row.setId(UUID.randomUUID());
        row.setUserId(userId);
        row.setFamilyId(family);
        row.setExpiresAt(expiresAt);
        when(rows.findForUpdateByTokenHash(RefreshTokenService.hash("token"))).thenReturn(Optional.of(row));
        return row;
    }

    void refused(String code) {
        assertThatThrownBy(() -> service.refresh(new RefreshTokenRequest("token"))).isInstanceOf(UnauthorizedException.class).hasMessageStartingWith(code);
        verify(rows, never()).saveAndFlush(any());
    }

    @Test
    void aRefreshKeepsTheSessionAndItsEnd() {
        var row = row(NOW.plusSeconds(3600));
        var answer = service.refresh(new RefreshTokenRequest("token"));
        assertThat(answer.refreshToken()).hasSize(43).isNotEqualTo("token");
        assertThat(answer.refreshExpiresAt()).isEqualTo(NOW.plusSeconds(3600));
        assertThat(row.getUsedAt()).isEqualTo(NOW);
        assertThat(row.getReplacedById()).isNotNull();
        verify(jwt).generateToken(any(), eq(family));
    }

    @Test
    void anUnknownRefreshTokenIsRefused() {
        refused("INVALID_REFRESH_TOKEN");
    }

    @ParameterizedTest
    @CsvSource({"1, true", "0, false", "-1, false"})
    void aRefreshTokenWorksUntilItsLastSecond(int secondsLeft, boolean works) {
        row(NOW.plusSeconds(secondsLeft));
        if (works) assertThat(service.refresh(new RefreshTokenRequest("token")).accessToken()).isEqualTo("access");
        else refused("REFRESH_TOKEN_EXPIRED");
    }

    @ParameterizedTest
    @CsvSource({"SIGNED_IN_ELSEWHERE, SESSION_REPLACED", "LOGOUT, INVALID_REFRESH_TOKEN", "PASSWORD_CHANGED, INVALID_REFRESH_TOKEN"})
    void anEndedSessionSaysWhetherItWasReplaced(String reason, String code) {
        row(NOW.plusSeconds(3600));
        when(rows.endReasons(family)).thenReturn(Set.of(reason));
        refused(code);
        verify(rows, never()).revokeFamily(any(), any(), any());
    }

    @ParameterizedTest
    @CsvSource({"59, true", "60, false"})
    void aUsedTokenIsAcceptedAgainOnlyWithinTheGraceWindow(int secondsAgo, boolean accepted) {
        var row = row(NOW.plusSeconds(3600));
        row.setUsedAt(NOW.minusSeconds(secondsAgo));
        var successor = new RefreshToken();
        successor.setId(UUID.randomUUID());
        row.setReplacedById(successor.getId());
        when(rows.findForUpdateById(successor.getId())).thenReturn(Optional.of(successor));
        if (accepted) {
            assertThat(service.refresh(new RefreshTokenRequest("token")).accessToken()).isEqualTo("access");
            assertThat(successor.getRevokeReason()).isEqualTo(RefreshTokenService.SUPERSEDED);
        } else {
            refused("INVALID_REFRESH_TOKEN");
            verify(sessions).revoked(userId, family, RefreshTokenService.REUSE_DETECTED);
        }
    }

    @ParameterizedTest
    @EnumSource(value = UserStatus.class, names = {"INACTIVE", "LOCKED"})
    void anUnavailableAccountEndsTheSession(UserStatus status) {
        row(NOW.plusSeconds(3600));
        when(details.loadUserById(userId)).thenReturn(principal(status));
        refused("INVALID_REFRESH_TOKEN");
        verify(rows).revokeFamily(eq(family), eq(RefreshTokenService.ACCOUNT_UNAVAILABLE), any());
    }

    // ---- changePassword ----

    User signedIn() {
        var user = UnitMocks.withId(new User(), userId);
        user.setEmail(EMAIL);
        user.setPasswordHash(HASH);
        user.setMustChangePassword(true);
        when(users.findById(userId)).thenReturn(Optional.of(user));
        UnitMocks.signIn(principal(UserStatus.ACTIVE));
        return user;
    }

    void unchanged(User user) {
        assertThat(user.getPasswordHash()).isEqualTo(HASH);
        verify(rows, never()).revokeUser(any(), any(), any());
        verify(events, never()).publishEvent(any(Object.class));
    }

    @Test
    void aNewPasswordReplacesTheOldOneAndEndsEverySession() {
        var user = signedIn();
        var answer = service.changePassword(new ChangePasswordRequest(PASSWORD, NEW_PASSWORD, NEW_PASSWORD));
        assertThat(ENCODER.matches(NEW_PASSWORD, user.getPasswordHash())).isTrue();
        assertThat(user.getPasswordChangedAt()).isEqualTo(NOW);
        assertThat(user.isMustChangePassword()).isFalse();
        assertThat(answer.refreshToken()).hasSize(43);
        verify(rows).revokeUser(userId, RefreshTokenService.PASSWORD_CHANGED, NOW);
        verify(events, times(2)).publishEvent(any(Object.class));
    }

    @Test
    void aWrongCurrentPasswordChangesNothing() {
        var user = signedIn();
        assertThatThrownBy(() -> service.changePassword(new ChangePasswordRequest("wrong", NEW_PASSWORD, NEW_PASSWORD))).isInstanceOf(BadRequestException.class);
        unchanged(user);
    }

    @Test
    void theSixthTryAfterFiveWrongCurrentPasswordsWaitsEvenWithTheRightOne() {
        var user = signedIn();
        for (int i = 0; i < 5; i++)
            assertThatThrownBy(() -> service.changePassword(new ChangePasswordRequest("wrong", NEW_PASSWORD, NEW_PASSWORD))).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.changePassword(new ChangePasswordRequest(PASSWORD, NEW_PASSWORD, NEW_PASSWORD))).isInstanceOf(TooManyRequestsException.class);
        unchanged(user);
    }

    @ParameterizedTest
    @CsvSource({"Another-passphrase-2, Another-passphrase-3", "Current-passphrase-1, Current-passphrase-1", "Eleven-char, Eleven-char"})
    void aMismatchedUnchangedOrShortNewPasswordIsRefused(String next, String again) {
        var user = signedIn();
        assertThatThrownBy(() -> service.changePassword(new ChangePasswordRequest(PASSWORD, next, again))).isInstanceOf(BadRequestException.class);
        unchanged(user);
    }

    @ParameterizedTest
    @CsvSource({"12, true", "72, true", "73, false"})
    void theNewPasswordHasTwelveCharactersToSeventyTwoBytes(int length, boolean accepted) {
        var user = signedIn();
        String next = "n".repeat(length);
        if (accepted) {
            service.changePassword(new ChangePasswordRequest(PASSWORD, next, next));
            assertThat(ENCODER.matches(next, user.getPasswordHash())).isTrue();
        } else {
            assertThatThrownBy(() -> service.changePassword(new ChangePasswordRequest(PASSWORD, next, next))).isInstanceOf(BadRequestException.class);
            unchanged(user);
        }
    }
}
