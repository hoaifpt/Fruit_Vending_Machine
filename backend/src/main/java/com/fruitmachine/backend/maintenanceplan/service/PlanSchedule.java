package com.fruitmachine.backend.maintenanceplan.service;

import com.fruitmachine.backend.maintenanceplan.entity.MaintenancePlan;
import com.fruitmachine.backend.maintenanceplan.enums.RepeatUnit;
import java.time.LocalDate;

/** Issue #128: the one place a plan's next due date is computed: by the calendar unit, else every intervalDays. */
public final class PlanSchedule {
    private PlanSchedule() {
    }

    public static LocalDate next(MaintenancePlan plan, LocalDate from) {
        return next(plan.getRepeatUnit(), plan.getIntervalDays(), from);
    }

    /** MONTHLY 31/01 -> 28/02 (29/02 in a leap year); YEARLY 29/02 -> 28/02. */
    public static LocalDate next(RepeatUnit unit, int intervalDays, LocalDate from) {
        if (unit == null) return from.plusDays(intervalDays);
        return switch (unit) {
            case DAILY -> from.plusDays(1);
            case WEEKLY -> from.plusWeeks(1);
            case MONTHLY -> from.plusMonths(1);
            case YEARLY -> from.plusYears(1);
        };
    }
}
