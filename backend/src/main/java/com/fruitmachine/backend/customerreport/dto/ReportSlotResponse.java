package com.fruitmachine.backend.customerreport.dto;

import java.util.UUID;

/** The column the sold bowl came from. */
public record ReportSlotResponse(UUID id, String slotCode) {
}
