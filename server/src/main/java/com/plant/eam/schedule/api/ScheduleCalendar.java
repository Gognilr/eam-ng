package com.plant.eam.schedule.api;

import java.time.LocalDate;
import java.time.YearMonth;

/** P4 §5 固定日历的原锚点日按目标月份截短。调用方先校验月日号。 */
public final class ScheduleCalendar {
    private ScheduleCalendar() {}

    public static LocalDate anchored(YearMonth month, int day) {
        return month.atDay(Math.min(day, month.lengthOfMonth()));
    }
}
