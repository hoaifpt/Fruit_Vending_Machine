package com.fruitmachine.backend.maintenanceplan;

import com.fruitmachine.backend.maintenanceplan.enums.RepeatUnit;
import com.fruitmachine.backend.maintenanceplan.service.PlanSchedule;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Issue #128: the next due date by the calendar. */
class PlanScheduleTest {
    @Test
    void calendarUnitsFollowTheCalendarAndNoUnitCountsDays() {
        assertThat(PlanSchedule.next(RepeatUnit.MONTHLY, 30, LocalDate.of(2027, 1, 31))).isEqualTo(LocalDate.of(2027, 2, 28));
        assertThat(PlanSchedule.next(RepeatUnit.MONTHLY, 30, LocalDate.of(2028, 1, 31))).isEqualTo(LocalDate.of(2028, 2, 29));
        assertThat(PlanSchedule.next(RepeatUnit.YEARLY, 365, LocalDate.of(2028, 2, 29))).isEqualTo(LocalDate.of(2029, 2, 28));
        assertThat(PlanSchedule.next(RepeatUnit.WEEKLY, 7, LocalDate.of(2026, 12, 14))).isEqualTo(LocalDate.of(2026, 12, 21));
        assertThat(PlanSchedule.next(RepeatUnit.DAILY, 1, LocalDate.of(2026, 12, 31))).isEqualTo(LocalDate.of(2027, 1, 1));
        assertThat(PlanSchedule.next(null, 10, LocalDate.of(2027, 1, 31))).isEqualTo(LocalDate.of(2027, 2, 10));
    }

    static com.fruitmachine.backend.maintenanceplan.entity.MaintenancePlan plan(RepeatUnit unit, int interval) {
        var plan = new com.fruitmachine.backend.maintenanceplan.entity.MaintenancePlan();
        plan.setRepeatUnit(unit);
        plan.setIntervalDays(interval);
        return plan;
    }

    @Test
    void reactivationMovesByWholePeriodsAndKeepsTheWeekdayAndTheDayOfTheMonth() {
        // Issue #164 (RUN-6).
        LocalDate today = LocalDate.of(2026, 12, 19);
        // Weekly from Monday 23/11 (3+ weeks ago) -> Monday 21/12.
        assertThat(PlanSchedule.firstOnOrAfter(plan(RepeatUnit.WEEKLY, 7), LocalDate.of(2026, 11, 23), today)).isEqualTo(LocalDate.of(2026, 12, 21));
        assertThat(PlanSchedule.firstOnOrAfter(plan(RepeatUnit.WEEKLY, 7), LocalDate.of(2026, 11, 28), today)).isEqualTo(today);
        assertThat(PlanSchedule.firstOnOrAfter(plan(RepeatUnit.MONTHLY, 30), LocalDate.of(2026, 1, 31), LocalDate.of(2026, 3, 1))).isEqualTo(LocalDate.of(2026, 3, 31));
        assertThat(PlanSchedule.firstOnOrAfter(plan(null, 10), LocalDate.of(2026, 12, 1), today)).isEqualTo(LocalDate.of(2026, 12, 21));
        assertThat(PlanSchedule.firstOnOrAfter(plan(RepeatUnit.DAILY, 1), LocalDate.of(2026, 12, 25), today)).as("not overdue").isEqualTo(LocalDate.of(2026, 12, 25));
    }
}
