package com.fruitmachine.backend.machine.kiosk.service;

import com.fruitmachine.backend.audit.service.AuditWriter;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.machine.entity.Machine;
import com.fruitmachine.backend.machine.enums.MachineStatus;
import com.fruitmachine.backend.machine.kiosk.dto.IssuedKioskCredentialResponse;
import com.fruitmachine.backend.machine.kiosk.dto.KioskPairingRequest;
import com.fruitmachine.backend.machine.kiosk.entity.KioskPairingCode;
import com.fruitmachine.backend.machine.kiosk.enums.KioskCredentialStatus;
import com.fruitmachine.backend.machine.kiosk.repository.KioskPairingCodeRepository;
import com.fruitmachine.backend.machine.repository.MachineRepository;
import com.fruitmachine.backend.support.UnitMocks;
import com.fruitmachine.backend.user.entity.User;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Issue #78: exchanging a pairing code for the kiosk key, without Spring and without a database. */
class KioskPairingServiceTest {
    static final Instant NOW = Instant.parse("2026-12-25T03:00:00Z");
    final UUID machineId = UUID.randomUUID(), credentialId = UUID.randomUUID();
    final KioskPairingCodeRepository codes = mock(KioskPairingCodeRepository.class);
    final MachineRepository machines = mock(MachineRepository.class);
    final KioskCredentialService credentials = mock(KioskCredentialService.class);
    final AuditWriter audit = mock(AuditWriter.class);
    final SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
    final EntityManager entityManager = mock(EntityManager.class);
    @SuppressWarnings("unchecked")
    final TypedQuery<UUID> query = mock(TypedQuery.class);
    final Machine machine = UnitMocks.withId(new Machine(), machineId);
    final KioskPairingCode code = UnitMocks.withId(new KioskPairingCode(), UUID.randomUUID());
    KioskPairingService service;

    @BeforeEach
    void anOpenCode() {
        var properties = new com.fruitmachine.backend.machine.kiosk.config.KioskProperties(
                new com.fruitmachine.backend.machine.kiosk.config.KioskProperties.Pairing(Duration.ofMinutes(10), "unit-test-secret", 5, 30),
                new com.fruitmachine.backend.machine.kiosk.config.KioskProperties.RateLimit(10, 10, 20, 120));
        service = UnitMocks.build(KioskPairingService.class, codes, machines, credentials, audit, limiter, entityManager, properties, Clock.fixed(NOW, ZoneOffset.UTC));
        machine.setCode("FV-001");
        machine.setName("Máy 1");
        code.setMachineId(machineId);
        code.setExpiresAt(NOW.plusSeconds(60));
        code.setCreatedBy(new User());
        when(entityManager.createQuery(anyString(), eq(UUID.class))).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.getResultList()).thenReturn(List.of(machineId));
        when(machines.findForUpdateById(machineId)).thenReturn(Optional.of(machine));
        when(codes.findForUpdateByCodeHash(anyString())).thenReturn(Optional.of(code));
        when(credentials.issueByPairing(eq(machineId), any(), any()))
                .thenReturn(new IssuedKioskCredentialResponse(credentialId, machineId, "abcdefghijkl", "the-key", KioskCredentialStatus.ACTIVE, NOW));
    }

    void refused(String typed) {
        assertThatThrownBy(() -> service.pair(new KioskPairingRequest(typed, null), "203.0.113.7")).isInstanceOf(BadRequestException.class)
                .hasMessage("INVALID_PAIRING_CODE: the pairing code is invalid or expired");
        verify(limiter).record(KioskPairingService.FAILED_KEY);
        verify(credentials, never()).issueByPairing(any(), any(), any());
        assertThat(code.getUsedAt()).isNull();
    }

    @Test
    void anOpenCodeGivesTheKeyOnceAndIsUsedUp() {
        var paired = service.pair(new KioskPairingRequest("K7QF-2M9A", "  Tablet sảnh "), "203.0.113.7");
        assertThat(paired.kioskKey()).isEqualTo("the-key");
        assertThat(paired.machine().code()).isEqualTo("FV-001");
        assertThat(code.getUsedAt()).isEqualTo(NOW);
        assertThat(code.getUsedCredentialId()).isEqualTo(credentialId);
        verify(credentials).issueByPairing(eq(machineId), any(), eq("Tablet sảnh"));
        verify(limiter, never()).record(any());
    }

    @ParameterizedTest
    @CsvSource({"K7QF-2M9A, K7QF2M9A", "k7qf 2m9a, K7QF2M9A", "OIL0-1234, 01101234"})
    void aCodeIsReadAsPeopleTypeIt(String typed, String read) {
        assertThat(KioskPairingService.normalize(typed)).isEqualTo(read);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "K7QF-2M9", "K7QF-2M9AB", "K7QF-2M9U", "K7QF-2M9!"})
    void aMalformedCodeIsRefusedWithoutALookup(String typed) {
        refused(typed);
        verify(entityManager, never()).createQuery(anyString(), eq(UUID.class));
    }

    @Test
    void anUnknownCodeIsRefused() {
        when(query.getResultList()).thenReturn(List.of());
        refused("K7QF-2M9A");
    }

    @ParameterizedTest
    @CsvSource({"1, true", "0, false", "-1, false"})
    void aCodeWorksUntilItExpires(int secondsLeft, boolean works) {
        code.setExpiresAt(NOW.plusSeconds(secondsLeft));
        if (works) assertThat(service.pair(new KioskPairingRequest("K7QF-2M9A", null), null).credentialId()).isEqualTo(credentialId);
        else refused("K7QF-2M9A");
    }

    @Test
    void aCancelledCodeIsRefused() {
        code.setCancelledAt(NOW.minusSeconds(5));
        refused("K7QF-2M9A");
    }

    @Test
    void aUsedCodeIsRefused() {
        code.setUsedAt(NOW.minusSeconds(5));
        assertThatThrownBy(() -> service.pair(new KioskPairingRequest("K7QF-2M9A", null), null)).isInstanceOf(BadRequestException.class);
        verify(credentials, never()).issueByPairing(any(), any(), any());
    }

    @ParameterizedTest
    @EnumSource(MachineStatus.class)
    void onlyAnInactiveMachineCannotBePaired(MachineStatus status) {
        machine.setStatus(status);
        if (status == MachineStatus.INACTIVE) refused("K7QF-2M9A");
        else assertThat(service.pair(new KioskPairingRequest("K7QF-2M9A", null), null).machine().status()).isEqualTo(status);
    }

    @ParameterizedTest
    @CsvSource({"64, true", "65, false"})
    void theDeviceLabelHasAtMostSixtyFourCharacters(int length, boolean accepted) {
        var request = new KioskPairingRequest("K7QF-2M9A", "x".repeat(length));
        if (accepted) assertThat(service.pair(request, null).kioskKey()).isEqualTo("the-key");
        else assertThatThrownBy(() -> service.pair(request, null)).isInstanceOf(BadRequestException.class).hasMessageContaining("deviceLabel");
    }
}
