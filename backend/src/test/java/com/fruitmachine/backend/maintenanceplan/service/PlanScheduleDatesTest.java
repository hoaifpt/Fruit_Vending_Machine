package com.fruitmachine.backend.maintenanceplan.service;

import com.fruitmachine.backend.maintenanceplan.entity.MaintenancePlan;
import com.fruitmachine.backend.maintenanceplan.enums.RepeatUnit;
import java.time.LocalDate;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/** The next date of a maintenance plan at the end of months, leap years and without a repeat unit. */
class PlanScheduleDatesTest {
    @ParameterizedTest
    @CsvSource(value = {"DAILY, 1, 2026-12-31, 2027-01-01", "WEEKLY, 7, 2026-12-28, 2027-01-04", "MONTHLY, 30, 2026-01-31, 2026-02-28", "MONTHLY, 30, 2028-01-31, 2028-02-29",
            "MONTHLY, 30, 2026-02-28, 2026-03-28", "YEARLY, 365, 2028-02-29, 2029-02-28", "NULL, 1, 2026-12-31, 2027-01-01", "NULL, 10, 2026-12-25, 2027-01-04"}, nullValues = "NULL")
    void oneRepeatLater(RepeatUnit unit, int days, LocalDate from, LocalDate expected) {
        assertThat(PlanSchedule.next(unit, days, from)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(value = {"WEEKLY, 7, 2026-12-01, 2026-12-01, 2026-12-01", "WEEKLY, 7, 2026-12-01, 2026-12-08, 2026-12-08", "WEEKLY, 7, 2026-12-01, 2026-12-09, 2026-12-15",
            "MONTHLY, 30, 2026-01-31, 2026-03-01, 2026-03-31", "NULL, 10, 2026-12-01, 2026-12-12, 2026-12-21", "DAILY, 1, 2027-01-10, 2026-12-25, 2027-01-10"}, nullValues = "NULL")
    void theFirstDateThatIsNotBeforeToday(RepeatUnit unit, int days, LocalDate from, LocalDate today, LocalDate expected) {
        var plan = new MaintenancePlan();
        plan.setRepeatUnit(unit);
        plan.setIntervalDays(days);
        assertThat(PlanSchedule.firstOnOrAfter(plan, from, today)).isEqualTo(expected);
    }
}
