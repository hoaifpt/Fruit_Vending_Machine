package com.fruitmachine.backend.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fruitmachine.backend.media.config.AzureBlobConfig;
import com.fruitmachine.backend.media.config.AzureBlobConfigAccess;
import com.fruitmachine.backend.media.config.MediaProperties;
import com.fruitmachine.backend.media.storage.InMemoryMediaStorage;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** Issue #80: no connection string = startup failure, except the test profile (in-memory storage); settings are validated, never printed. */
class AzureBlobConfigTest {
    static MediaProperties properties(String connectionString) {
        return new MediaProperties(connectionString, null, "catalog", "private", Duration.ofMinutes(5), Duration.ofSeconds(10), 4, Duration.ofDays(7), false);
    }

    @Test
    void aMissingConnectionStringStopsStartupOutsideTests() {
        var environment = new MockEnvironment();
        environment.setActiveProfiles("prod", "staging");
        assertThatThrownBy(() -> new AzureBlobConfig().mediaStorage(properties(" "), environment, Clock.systemUTC()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("AZURE_STORAGE_CONNECTION_STRING");
        assertThatThrownBy(() -> new AzureBlobConfig().mediaStorage(properties(null), new MockEnvironment(), Clock.systemUTC()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theTestProfileUsesTheInMemoryStorage() {
        var environment = new MockEnvironment();
        environment.setActiveProfiles("test");
        assertThat(new AzureBlobConfig().mediaStorage(properties(null), environment, Clock.systemUTC())).isInstanceOf(InMemoryMediaStorage.class);
    }

    @Test
    void theDevProfileFallsBackToLocalAzuriteEvenForAnEmptyValue() {
        assertThat(AzureBlobConfigAccess.withDevelopmentDefault(properties(""), true).connectionString()).isEqualTo("UseDevelopmentStorage=true");
        assertThat(AzureBlobConfigAccess.withDevelopmentDefault(properties(null), true).connectionString()).isEqualTo("UseDevelopmentStorage=true");
        assertThat(AzureBlobConfigAccess.withDevelopmentDefault(properties("AccountName=x"), true).connectionString()).isEqualTo("AccountName=x");
        assertThat(AzureBlobConfigAccess.withDevelopmentDefault(properties(""), false).hasConnectionString()).isFalse();
    }

    @Test
    void settingsAreValidatedAndTheConnectionStringIsNeverPrinted() {
        assertThat(properties("DefaultEndpointsProtocol=https;AccountName=a;AccountKey=c2VjcmV0").toString())
                .contains("connectionString=***").doesNotContain("AccountKey", "c2VjcmV0");
        assertThatThrownBy(() -> new MediaProperties(null, null, "same", "same", Duration.ofMinutes(5), Duration.ofSeconds(1), 1, Duration.ZERO, false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MediaProperties(null, null, "catalog", "private", Duration.ofHours(2), Duration.ofSeconds(1), 1, Duration.ZERO, false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MediaProperties(null, null, "catalog", "private", Duration.ofMinutes(5), Duration.ofSeconds(1), 0, Duration.ZERO, false))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
