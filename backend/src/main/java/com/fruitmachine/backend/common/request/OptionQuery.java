package com.fruitmachine.backend.common.request;

import com.fruitmachine.backend.common.exception.BadRequestException;
import java.util.Locale;
import org.springframework.data.domain.Limit;

/** Issue #107: the lookups behind select boxes: at most 20 rows, {@code q} is a case-insensitive literal substring. */
public final class OptionQuery {
    public static final Limit LIMIT = Limit.of(20);
    private static final int MAX_LENGTH = 200;

    private OptionQuery() {
    }

    /** Stripped and lower case; empty when missing (LOCATE of an empty string matches every row). */
    public static String needle(String q) {
        String needle = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        if (needle.length() > MAX_LENGTH) throw new BadRequestException("q must not exceed " + MAX_LENGTH + " characters");
        return needle;
    }
}
