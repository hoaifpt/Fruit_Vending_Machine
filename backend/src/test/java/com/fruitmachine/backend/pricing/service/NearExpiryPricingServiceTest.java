package com.fruitmachine.backend.pricing.service;

import com.fruitmachine.backend.common.time.BusinessCalendar;
import com.fruitmachine.backend.config.properties.BusinessProperties;
import com.fruitmachine.backend.pricing.enums.DiscountReason;
import com.fruitmachine.backend.pricing.model.DiscountSetting;
import com.fruitmachine.backend.product.entity.Product;
import com.fruitmachine.backend.product.entity.ProductBatch;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/** priceFor at the limits of the percent, of whole dong and of the business day (Vietnam, UTC+7). */
class NearExpiryPricingServiceTest {
    // 25/12/2026 10:00 in Vietnam.
    static final Instant NOW = Instant.parse("2026-12-25T03:00:00Z");
    final NearExpiryPricingService service = new NearExpiryPricingService(new BusinessCalendar(Clock.fixed(NOW, ZoneOffset.UTC), new BusinessProperties("Asia/Ho_Chi_Minh")));

    com.fruitmachine.backend.pricing.model.BowlPrice price(String price, String expiresAt, boolean enabled, int percent) {
        var product = new Product();
        product.setPrice(new BigDecimal(price));
        var batch = new ProductBatch();
        batch.setExpiresAt(Instant.parse(expiresAt));
        return service.priceFor(product, batch, NOW, new DiscountSetting(enabled, percent));
    }

    @ParameterizedTest
    @CsvSource({"35000, 1, 34650.00", "35000, 50, 17500.00", "35000, 90, 3500.00", "35001, 50, 17500.00", "99999, 33, 66999.00", "1, 50, 0.00", "1, 1, 0.00"})
    void theDiscountIsRoundedDownToWholeDong(String original, int percent, String unit) {
        var result = price(original, "2026-12-25T10:00:00Z", true, percent);
        assertThat(result.unitPrice()).isEqualTo(new BigDecimal(unit));
        assertThat(result.discountPercent()).isEqualTo(percent);
        assertThat(result.reason()).isEqualTo(DiscountReason.NEAR_EXPIRY);
    }

    /** Midnight in Vietnam is 17:00 UTC of the day before. */
    @ParameterizedTest
    @CsvSource({"2026-12-24T16:59:59Z, false", "2026-12-24T17:00:00Z, true", "2026-12-25T16:59:59Z, true", "2026-12-25T17:00:00Z, false"})
    void onlyABowlThatExpiresTodayIsDiscounted(String expiresAt, boolean discounted) {
        var result = price("35000", expiresAt, true, 50);
        assertThat(result.discounted()).isEqualTo(discounted);
        assertThat(result.unitPrice()).isEqualTo(new BigDecimal(discounted ? "17500.00" : "35000.00"));
    }

    @ParameterizedTest
    @CsvSource({"35000, 35000.00", "35000.00, 35000.00"})
    void aDisabledSettingCostsTheFullPrice(String original, String unit) {
        var result = price(original, "2026-12-25T10:00:00Z", false, 50);
        assertThat(result.unitPrice()).isEqualTo(new BigDecimal(unit));
        assertThat(result.discountPercent()).isZero();
        assertThat(result.reason()).isEqualTo(DiscountReason.NONE);
    }
}
