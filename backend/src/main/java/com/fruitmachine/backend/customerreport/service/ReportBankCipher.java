package com.fruitmachine.backend.customerreport.service;

import com.fruitmachine.backend.customerreport.config.PublicReportProperties;
import com.fruitmachine.backend.customerreport.dto.ReportBankResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.stream.Collectors;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Issue #114: the customers' bank account numbers and holders at rest: AES-256-GCM with a random IV per value, stored as
 * {@code v1:<iv>:<ciphertext and tag>} (base64). The key comes from REPORT_BANK_ENCRYPTION_KEY only; without a valid one the backend does not
 * start. Neither the key nor a value is ever logged or part of an exception message.
 */
@Slf4j
@Component
public class ReportBankCipher {
    private static final String VERSION = "v1", ALGORITHM = "AES/GCM/NoPadding";
    private static final int KEY_BYTES = 32, IV_BYTES = 12, TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final SecretKey key;

    public ReportBankCipher(PublicReportProperties properties) {
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(properties.bankEncryptionKey());
        } catch (IllegalArgumentException ex) {
            raw = new byte[0];
        }
        if (raw.length != KEY_BYTES)
            throw new IllegalStateException("REPORT_BANK_ENCRYPTION_KEY (app.public-report.bank-encryption-key) must be the base64 of 32 random bytes:"
                    + " openssl rand -base64 32");
        this.key = new SecretKeySpec(raw, "AES");
    }

    public String encrypt(String value) {
        byte[] iv = new byte[IV_BYTES];
        RANDOM.nextBytes(iv);
        try {
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            Base64.Encoder base64 = Base64.getEncoder();
            return VERSION + ":" + base64.encodeToString(iv) + ":" + base64.encodeToString(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Bank details could not be encrypted", ex);
        }
    }

    /** null when the value cannot be read (another key, damaged): the report stays usable. */
    public String decrypt(String stored) {
        if (stored == null) return null;
        String[] parts = stored.split(":");
        if (parts.length != 3 || !VERSION.equals(parts[0])) return null;
        try {
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, Base64.getDecoder().decode(parts[1])));
            return new String(cipher.doFinal(Base64.getDecoder().decode(parts[2])), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            log.error("Bank details of a customer report could not be decrypted: REPORT_BANK_ENCRYPTION_KEY differs from the one that stored them");
            return null;
        }
    }

    /** @return null for a report without bank details (older ones, the machine form, deleted after the retention) */
    public ReportBankResponse view(String bankName, String numberEnc, String last4, String holderEnc, boolean full) {
        if (bankName == null) return null;
        String holder = decrypt(holderEnc);
        if (full) return new ReportBankResponse(bankName, decrypt(numberEnc), holder, false);
        String initials = holder == null ? null : Arrays.stream(holder.split(" ")).filter(part -> !part.isEmpty())
                .map(part -> part.substring(0, part.offsetByCodePoints(0, 1))).collect(Collectors.joining("."));
        return new ReportBankResponse(bankName, "****" + last4, initials, true);
    }
}
