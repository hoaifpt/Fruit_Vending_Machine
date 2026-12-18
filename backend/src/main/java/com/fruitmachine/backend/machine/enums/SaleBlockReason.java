package com.fruitmachine.backend.machine.enums;

import io.swagger.v3.oas.annotations.media.Schema;

/** Issue #151: why a machine takes no order now. The status comes first: a machine in MAINTENANCE reports MAINTENANCE even when offline. */
@Schema(name = "SaleBlockReason", enumAsRef = true, description = "Issue #151: OFFLINE (the machine is not connected: Last Will received, silent longer than "
        + "the offline threshold, or never seen), MAINTENANCE (sales stopped for maintenance), INACTIVE (taken out of service).")
public enum SaleBlockReason {
    OFFLINE, MAINTENANCE, INACTIVE
}
