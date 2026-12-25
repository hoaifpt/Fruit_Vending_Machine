package com.fruitmachine.backend.sensor.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fruitmachine.backend.config.properties.TelemetryProperties;
import com.fruitmachine.backend.machine.service.MachinePresenceService;
import com.fruitmachine.backend.mqtt.MachineEnvelope;
import com.fruitmachine.backend.sensor.entity.SensorReading;
import com.fruitmachine.backend.sensor.event.TelemetryRecordedEvent;
import com.fruitmachine.backend.sensor.repository.SensorReadingRepository;
import com.fruitmachine.backend.support.UnitMocks;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** Which temperature readings of a machine are stored, without Spring and without a database. */
class TelemetryServiceTest {
    static final Instant NOW = Instant.parse("2026-12-25T03:00:00Z");
    final UUID machine = UUID.randomUUID();
    final SensorReadingRepository readings = mock(SensorReadingRepository.class);
    final MachinePresenceService presence = mock(MachinePresenceService.class);
    final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    final TelemetryService service = UnitMocks.build(TelemetryService.class, readings, presence, events, new TelemetryProperties(Duration.ofSeconds(10), Duration.ofMinutes(10)));

    void send(String messageId, String payload, long second) throws Exception {
        service.record(machine, "FV-001", messageId, new ObjectMapper().readTree(payload), NOW.plusSeconds(second));
    }

    void stored(int times) {
        verify(readings, times(times)).save(any(SensorReading.class));
    }

    @ParameterizedTest
    @CsvSource({"4.5, 4.50", "4.005, 4.01", "4.004, 4.00", "-40, -40.00", "85, 85.00", "0, 0.00"})
    void aReadingInTheSensorRangeIsStoredWithTwoDecimals(String sent, String kept) throws Exception {
        send("m-1", "{\"temperature\":" + sent + "}", 0);
        stored(1);
        verify(events).publishEvent(new TelemetryRecordedEvent(machine, new BigDecimal(kept), NOW));
        verify(presence).touch(machine, "FV-001", NOW);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"temperature\":-40.01}", "{\"temperature\":85.01}", "{\"temperature\":\"4.5\"}", "{\"temperature\":null}", "{}", "{\"temperature\":true}",
            "{\"pressure\":60}"})
    void anotherPayloadIsRefusedAndTheMachineIsNotSeen(String payload) {
        assertThatThrownBy(() -> send("m-1", payload, 0)).isInstanceOf(MachineEnvelope.Invalid.class);
        verifyNoInteractions(readings, presence, events);
    }

    @ParameterizedTest
    @CsvSource({"9, 1", "10, 2"})
    void readingsAreAtLeastTenSecondsApart(long secondsLater, int stored) throws Exception {
        send("m-1", "{\"temperature\":4}", 0);
        send("m-2", "{\"temperature\":5}", secondsLater);
        stored(stored);
        verify(presence, times(2)).touch(any(), any(), any());
    }

    @ParameterizedTest
    @CsvSource({"600, 1", "601, 2"})
    void aRepeatedMessageIsDroppedForTenMinutes(long secondsLater, int stored) throws Exception {
        send("m-1", "{\"temperature\":4}", 0);
        send("m-1", "{\"temperature\":4}", secondsLater);
        stored(stored);
    }

    @Test
    void machinesDoNotLimitEachOther() throws Exception {
        send("m-1", "{\"temperature\":4}", 0);
        service.record(UUID.randomUUID(), "FV-002", "m-1", new ObjectMapper().readTree("{\"temperature\":4}"), NOW);
        stored(2);
    }
}
