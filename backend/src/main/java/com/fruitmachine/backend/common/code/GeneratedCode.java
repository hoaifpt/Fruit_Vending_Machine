package com.fruitmachine.backend.common.code;

import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/** Issue #124: codes like SP-261213-K7QF: a prefix, the business date and 4 characters that cannot be mistaken for each other. */
public final class GeneratedCode {
    public static final String ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    public static final int ATTEMPTS = 5;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyMMdd");

    private GeneratedCode() {
    }

    public static String next(String prefix, LocalDate businessDate) {
        StringBuilder code = new StringBuilder(prefix).append('-').append(DATE.format(businessDate)).append('-');
        for (int i = 0; i < 4; i++) code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        return code.toString();
    }

    /** A code {@code taken} does not hold yet; after {@link #ATTEMPTS} taken ones the caller fails (500). */
    public static String free(String prefix, LocalDate businessDate, java.util.function.Predicate<String> taken) {
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            String code = next(prefix, businessDate);
            if (!taken.test(code)) return code;
        }
        throw new IllegalStateException("No free " + prefix + " code for " + businessDate + " after " + ATTEMPTS + " attempts");
    }
}
