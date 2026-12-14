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
}
