package com.fruitmachine.backend.maintenanceplan.enums;

/** Issue #128: a plan repeating by the calendar; intervalDays then holds 1 / 7 / 30 / 365 for older readers. */
public enum RepeatUnit {
    DAILY(1, 0), WEEKLY(7, 6), MONTHLY(30, 27), YEARLY(365, 30);

    private final int intervalDays;
    private final int maxLeadDays;

    RepeatUnit(int intervalDays, int maxLeadDays) {
        this.intervalDays = intervalDays;
        this.maxLeadDays = maxLeadDays;
    }

    public int intervalDays() {
        return intervalDays;
    }

    public int maxLeadDays() {
        return maxLeadDays;
    }
}
