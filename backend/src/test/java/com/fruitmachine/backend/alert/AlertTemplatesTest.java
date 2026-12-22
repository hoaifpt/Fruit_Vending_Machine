package com.fruitmachine.backend.alert;

import com.fruitmachine.backend.alert.service.AlertTemplates;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

/** Issue #146: the temperature text gives the value, the range and the time, written the Vietnamese way. */
class AlertTemplatesTest {
    @Test
    void temperatureUsesCommaDecimalsWithoutTrailingZerosAndTheLocalTime() {
        String text = AlertTemplates.temperature("FV-01", new BigDecimal("9.50"), new BigDecimal("2.0"), new BigDecimal("8"),
                Instant.parse("2026-12-15T06:05:00Z"), ZoneId.of("Asia/Ho_Chi_Minh"));
        assertThat(text).isEqualTo("Máy FV-01: nhiệt độ 9,5 °C ngoài khoảng 2–8 °C lúc 13:05 15/12/2026. Máy vẫn bán: kiểm tra làm lạnh.");
        assertThat(AlertTemplates.temperature("FV-02", new BigDecimal("-1.25"), new BigDecimal("0"), new BigDecimal("4.5"),
                Instant.parse("2026-12-15T23:30:00Z"), ZoneId.of("Asia/Ho_Chi_Minh"))).contains("-1,25 °C ngoài khoảng 0–4,5 °C lúc 06:30 16/12/2026");
    }
}
