package com.fruitmachine.backend.common.error;

import com.fruitmachine.backend.common.exception.ConflictException;
import java.util.Map;

/**
 * Issue #166: the optional version a form sends back with an edit. Checked under the row lock, before the change is validated: present and
 * different from the current one → 409 STALE_VERSION with params.currentVersion, nothing changed; missing → no check (older forms keep working).
 */
public final class Versions {
    private Versions() {
    }

    public static void require(Long expected, long current) {
        if (expected != null && expected != current)
            throw new ConflictException(ErrorCode.STALE_VERSION, Map.of("currentVersion", current),
                    "STALE_VERSION: the record was changed meanwhile (version " + current + "); reload and try again");
    }

    /** A JPA @Version still null (never flushed) counts as 0. */
    public static long of(Long version) {
        return version == null ? 0 : version;
    }
}
