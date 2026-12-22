package com.fruitmachine.backend.realtime;

import com.fruitmachine.backend.realtime.config.RealtimeProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RealtimePropertiesTest {
    private static RealtimeProperties with(boolean enabled, String origins) {
        return new RealtimeProperties(enabled, origins, null, null, null, null, null, null, null, null, null, null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " , ", "*", "https://ok.example, *", "https://*.example", "ok.example", "https://ok.example/app"})
    void enabledNeedsExactOrigins(String origins) {
        assertThatThrownBy(() -> with(true, origins)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("REALTIME_ALLOWED_ORIGINS");
        with(false, origins);
    }

    @Test
    void severalOriginsAndTheContractDefaults() {
        var properties = with(true, " https://a.example , http://localhost:5173 ");
        assertThat(properties.allowedOriginList()).containsExactly("https://a.example", "http://localhost:5173");
        assertThat(properties.authTimeout()).hasSeconds(5);
        assertThat(properties.heartbeat()).hasSeconds(25);
        assertThat(properties.coalesceWindow()).hasMillis(300);
        assertThat(properties.topicOnlyInterval()).hasSeconds(5);
        assertThat(properties.queueCapacity()).isEqualTo(10_000);
    }
}
