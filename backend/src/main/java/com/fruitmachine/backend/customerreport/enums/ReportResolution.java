package com.fruitmachine.backend.customerreport.enums;

import java.util.Set;

/** How a report was closed: resolve uses REFUNDED, FIXED, NO_ACTION_NEEDED; reject uses SPAM, DUPLICATE. */
public enum ReportResolution {
    REFUNDED, FIXED, NO_ACTION_NEEDED, SPAM, DUPLICATE,
    /** Issue #116: set by the system only, when Staff handed the jammed bowl to the customer. */
    DELIVERED_MANUALLY;

    public static final Set<ReportResolution> RESOLVE = Set.of(REFUNDED, FIXED, NO_ACTION_NEEDED);
    public static final Set<ReportResolution> REJECT = Set.of(SPAM, DUPLICATE);
}
