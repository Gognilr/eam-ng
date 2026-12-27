package com.plant.eam.inspection.scenario;

import static com.plant.eam.inspection.api.PlanModel.*;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.inspection.domain.InspectionWindows;
import com.plant.eam.schedule.api.ScheduleCalendar;

import org.junit.jupiter.api.*;

import java.time.*;
import java.util.*;

@DisplayName("AC-INSP-001 排程按工厂时区跨日连续计算，班次跨日且缺配置不补默认")
class AC_INSP_001_WindowsTest {
    private final InspectionWindows windowsForPlan =
            new InspectionWindows(ScheduleCalendar::anchored);
    private final LocalDate day = LocalDate.of(2026, 12, 31);
    private final OffsetDateTime at = OffsetDateTime.parse("2026-12-31T15:00:00Z");

    @Test
    void anchoredHoursNeverResetAtMidnight() {
        var hours =
                new Frequency(
                        FrequencyKind.EVERY_N_HOURS, "23:00", 5, null, null, null, null, null);
        var windows = windowsForPlan.starts(day, null, hours, List.of(), at, at.plusDays(1));
        assertThat(windows)
                .containsExactly(
                        at.withOffsetSameInstant(ZoneOffset.ofHours(8)),
                        at.plusHours(5).withOffsetSameInstant(ZoneOffset.ofHours(8)),
                        at.plusHours(10).withOffsetSameInstant(ZoneOffset.ofHours(8)),
                        at.plusHours(15).withOffsetSameInstant(ZoneOffset.ofHours(8)),
                        at.plusHours(20).withOffsetSameInstant(ZoneOffset.ofHours(8)));
        assertThat(windowsForPlan.starts(day, day, hours, List.of(), at, at.plusDays(1)))
                .containsExactly(windows.getFirst());
    }

    @Test
    void matchesActualDatesAndDoesNotDoubleCountEnd() {
        var month = new Frequency(FrequencyKind.MONTHLY, "23:00", null, null, null, 31, null, null);
        assertThat(windowsForPlan.starts(day, null, month, List.of(), at, at.plusDays(1)))
                .hasSize(1);
        var feb = OffsetDateTime.parse("2027-02-28T23:00:00+08:00");
        assertThat(
                        windowsForPlan.starts(
                                day, null, month, List.of(), feb, feb.plusMonths(1).plusDays(4)))
                .containsExactly(feb, OffsetDateTime.parse("2027-03-31T23:00:00+08:00"));
        var week = new Frequency(FrequencyKind.WEEKLY, "23:00", null, null, 4, null, null, null);
        assertThat(windowsForPlan.starts(day, null, week, List.of(), at, at.plusDays(1)))
                .hasSize(1);
        var times =
                new Frequency(
                        FrequencyKind.TIMES_OF_DAY,
                        null,
                        null,
                        List.of("23:00", "01:00"),
                        null,
                        null,
                        null,
                        null);
        assertThat(windowsForPlan.starts(day, null, times, List.of(), at, at.plusDays(1)))
                .hasSize(2);
    }

    @Test
    void shiftOffsetsIncludeThePreviousDayAndRejectBadParameters() {
        var shifts = List.of("06:00", "14:00", "22:00");
        var f =
                new Frequency(
                        FrequencyKind.PER_SHIFT,
                        null,
                        null,
                        null,
                        null,
                        null,
                        List.of(0, 180),
                        null);
        var windows = windowsForPlan.starts(day, null, f, shifts, at.plusHours(1), at.plusDays(1));
        assertThat(windows).hasSize(6);
        assertThat(windows.getFirst()).isEqualTo(OffsetDateTime.parse("2027-01-01T01:00:00+08:00"));
        for (List<String> bad :
                List.of(List.<String>of(), List.of("08:00", "08:00"), List.of("08:00", "09:00"))) {
            assertThatThrownBy(() -> windowsForPlan.starts(day, null, f, bad, at, at.plusDays(1)))
                    .isInstanceOf(BizException.class);
        }
    }
}
