package com.fruitmachine.backend.customerreport.enums;

import java.util.Set;

/** How a report was closed: resolve uses FIXED, NO_ACTION_NEEDED; reject uses SPAM, DUPLICATE, NOT_VALID (issue #164); REFUNDED is set by the system (issue #134). */
public enum ReportResolution {
    REFUNDED, FIXED, NO_ACTION_NEEDED, SPAM, DUPLICATE,
    /** Issue #164 (L1): "Không đúng sự thật". */
    NOT_VALID,
    /** History, no longer written (issue #208): Staff handed the jammed bowl to the customer (issue #116). Old reports carry it. */
    DELIVERED_MANUALLY;

    /** Issue #134 (X6c): REFUNDED only from a recorded refund (confirm-refund, RefundService). */
    public static final Set<ReportResolution> RESOLVE = Set.of(FIXED, NO_ACTION_NEEDED);
    public static final Set<ReportResolution> REJECT = Set.of(SPAM, DUPLICATE, NOT_VALID);
}
