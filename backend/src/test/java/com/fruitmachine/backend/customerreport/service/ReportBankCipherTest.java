package com.fruitmachine.backend.customerreport.service;

import com.fruitmachine.backend.customerreport.config.PublicReportProperties;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Issue #114: bank details of customers are encrypted and masked. The keys are made up for this test. */
class ReportBankCipherTest {
    static final String NUMBER = "0123456789";
    final ReportBankCipher cipher = cipher(key(32, 1));

    static String key(int bytes, int fill) {
        byte[] raw = new byte[bytes];
        java.util.Arrays.fill(raw, (byte) fill);
        return Base64.getEncoder().encodeToString(raw);
    }

    static ReportBankCipher cipher(String key) {
        return new ReportBankCipher(new PublicReportProperties(null, null, null, null, null, null, null, key, null));
    }

    @Test
    void theSameValueIsStoredDifferentlyEachTimeAndReadBack() {
        String first = cipher.encrypt(NUMBER), second = cipher.encrypt(NUMBER);
        assertThat(first).startsWith("v1:").doesNotContain(NUMBER).isNotEqualTo(second);
        assertThat(cipher.decrypt(first)).isEqualTo(NUMBER);
        assertThat(cipher.decrypt(second)).isEqualTo(NUMBER);
    }

    @Test
    void anotherKeyReadsNothing() {
        assertThat(cipher(key(32, 2)).decrypt(cipher.encrypt(NUMBER))).isNull();
    }

    @Test
    void aChangedValueReadsNothing() {
        String stored = cipher.encrypt(NUMBER);
        int last = stored.lastIndexOf(':') + 1;
        String changed = stored.substring(0, last) + (stored.charAt(last) == 'A' ? 'B' : 'A') + stored.substring(last + 1);
        assertThat(cipher.decrypt(changed)).isNull();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "v1:only-two", "v2:AAAA:AAAA", "v1:***:***"})
    void anUnreadableValueReadsNothing(String stored) {
        assertThat(cipher.decrypt(stored)).isNull();
    }

    @ParameterizedTest
    @CsvSource({"16", "31", "33", "0"})
    void theKeyHasExactlyThirtyTwoBytes(int bytes) {
        assertThatThrownBy(() -> cipher(key(bytes, 1))).isInstanceOf(IllegalStateException.class).hasMessageContaining("REPORT_BANK_ENCRYPTION_KEY");
    }

    @Test
    void onlyRefundersSeeTheWholeNumber() {
        String number = cipher.encrypt(NUMBER), holder = cipher.encrypt("NGUYEN VAN AN");
        var masked = cipher.view("VCB", number, "6789", holder, false);
        assertThat(masked.accountNumber()).isEqualTo("****6789");
        assertThat(masked.accountHolder()).isEqualTo("N.V.A");
        assertThat(masked.masked()).isTrue();
        var full = cipher.view("VCB", number, "6789", holder, true);
        assertThat(full.accountNumber()).isEqualTo(NUMBER);
        assertThat(full.accountHolder()).isEqualTo("NGUYEN VAN AN");
        assertThat(full.toString()).doesNotContain(NUMBER, "NGUYEN");
        assertThat(cipher.view(null, null, null, null, true)).isNull();
    }
}
