package com.fruitmachine.backend.maintenanceplan.event;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Issue #101: a due occurrence of a maintenance plan got no work order (MACHINE_INACTIVE, PLAN_HAS_OPEN_WORK_ORDER). Published once per occurrence and note inside the generation transaction;
 * MaintenancePlanNotifier tells the WORK_ORDER_MANAGE holders after the commit.
 */
public record MaintenancePlanSkippedEvent(UUID planId, String note, LocalDate occurrence, UUID workOrderId) { }
