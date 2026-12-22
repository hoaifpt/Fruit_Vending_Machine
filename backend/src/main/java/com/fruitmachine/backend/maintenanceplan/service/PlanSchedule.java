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

    /**
     * Issue #164 (RUN-6): the first date of the plan's cadence on or after {@code today}, counted in whole periods from {@code from} (so the weekday
     * and the day of the month stay: MONTHLY from 31/01 gives 28/02 then 31/03). {@code from} itself when it is not before today.
     */
    public static LocalDate firstOnOrAfter(MaintenancePlan plan, LocalDate from, LocalDate today) {
        LocalDate date = from;
        for (int k = 1; date.isBefore(today); k++) {
            date = switch (plan.getRepeatUnit() == null ? null : plan.getRepeatUnit()) {
                case null -> from.plusDays((long) plan.getIntervalDays() * k);
                case DAILY -> from.plusDays(k);
                case WEEKLY -> from.plusWeeks(k);
                case MONTHLY -> from.plusMonths(k);
                case YEARLY -> from.plusYears(k);
            };
        }
        return date;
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
