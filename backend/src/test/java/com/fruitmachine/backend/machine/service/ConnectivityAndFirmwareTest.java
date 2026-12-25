package com.fruitmachine.backend.machine.service;

import com.fruitmachine.backend.config.properties.MachineHealthProperties;
import com.fruitmachine.backend.machine.enums.MachineConnectivity;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/** The connectivity thresholds (60 s, 180 s) and the firmware version rule at their limits. */
class ConnectivityAndFirmwareTest {
    static final Instant NOW = Instant.parse("2026-12-25T03:00:00Z");
    static final ConnectivityEvaluator CONNECTIVITY =
            new ConnectivityEvaluator(new MachineHealthProperties(Duration.ofSeconds(60), Duration.ofSeconds(180)), Clock.systemUTC());

    @ParameterizedTest
    @CsvSource({"0, ONLINE", "60, ONLINE", "61, WARNING", "180, WARNING", "181, OFFLINE"})
    void silenceDecidesTheConnectivity(long secondsSilent, MachineConnectivity expected) {
        assertThat(CONNECTIVITY.evaluate(NOW.minusSeconds(secondsSilent), null, NOW)).isEqualTo(expected);
    }

    /** The Last Will: offline at once, until a newer message arrives. */
    @ParameterizedTest
    @CsvSource(value = {"NULL, NULL, NEVER_SEEN", "NULL, 5, NEVER_SEEN", "10, 5, OFFLINE", "10, 10, OFFLINE", "5, 10, ONLINE"}, nullValues = "NULL")
    void theLastWillCountsUntilTheNextMessage(Long seenSecondsAgo, Long offlineSecondsAgo, MachineConnectivity expected) {
        assertThat(CONNECTIVITY.evaluate(ago(seenSecondsAgo), ago(offlineSecondsAgo), NOW)).isEqualTo(expected);
    }

    static Instant ago(Long seconds) {
        return seconds == null ? null : NOW.minusSeconds(seconds);
    }

    @ParameterizedTest
    @CsvSource(value = {"0.5.0, true", "v0.5.0, true", "0.5, true", "0.5.1-rc1, true", "0.10.0, true", "1.0.0, true", "0.4.9, false", "0.4, false", "NULL, false",
            "'', false", "latest, false", "0.5.0.1, false"}, nullValues = "NULL")
    void gateControlsNeedFirmwareZeroFive(String reported, boolean supported) {
        assertThat(FirmwareVersion.hasColumnControls(reported)).isEqualTo(supported);
    }
}
