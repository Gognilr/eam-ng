package com.plant.eam.schedule.domain;

import com.plant.eam.common.api.BizException;
import com.plant.eam.schedule.api.RecurrenceRuleView;
import com.plant.eam.schedule.api.ScheduleCalendar;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.Set;
import tools.jackson.databind.JsonNode;

public final class ScheduleCycleCalculator {

    private static final int MAX_CALENDAR_MONTH = 12;
    private static final int MONTH_SEARCH_LIMIT = 12;

    public LocalDate nextDate(RecurrenceRuleView rule, LocalDate baseDate) {
        if (rule == null || baseDate == null) {
            throw new BizException(ScheduleErrors.RULE_CALCULATION_FAILED);
        }
        if (rule.calendarSpec() != null && !rule.calendarSpec().isNull()) {
            return nextCalendarDate(rule, baseDate);
        }
        if (rule.intervalValue() == null || rule.intervalValue() <= 0) {
            throw new BizException(ScheduleErrors.RULE_CALCULATION_FAILED);
        }
        return switch (rule.intervalUnit()) {
            case "DAY" -> baseDate.plusDays(rule.intervalValue());
            case "WEEK" -> baseDate.plusWeeks(rule.intervalValue());
            case "MONTH" -> addMonths(rule, baseDate, rule.intervalValue());
            case "YEAR" -> addMonths(rule, baseDate, Math.multiplyExact(rule.intervalValue(), 12));
            default -> throw new BizException(ScheduleErrors.RULE_CALCULATION_FAILED);
        };
    }

    private LocalDate nextCalendarDate(RecurrenceRuleView rule, LocalDate baseDate) {
        JsonNode monthsNode = rule.calendarSpec().get("months");
        if (monthsNode == null || !monthsNode.isArray() || monthsNode.isEmpty()) {
            throw new BizException(ScheduleErrors.RULE_CALCULATION_FAILED);
        }
        Set<Integer> months = new HashSet<>();
        for (JsonNode value : monthsNode) {
            if (!value.canConvertToInt()
                    || value.intValue() < 1
                    || value.intValue() > MAX_CALENDAR_MONTH) {
                throw new BizException(ScheduleErrors.RULE_CALCULATION_FAILED);
            }
            months.add(value.intValue());
        }
        int day = rule.anchorDate().getDayOfMonth();
        YearMonth candidate = YearMonth.from(baseDate);
        for (int monthOffset = 1; monthOffset <= MONTH_SEARCH_LIMIT; monthOffset++) {
            candidate = candidate.plusMonths(1);
            if (months.contains(candidate.getMonthValue())) {
                return ScheduleCalendar.anchored(candidate, day);
            }
        }
        throw new BizException(ScheduleErrors.RULE_CALCULATION_FAILED);
    }

    private LocalDate addMonths(RecurrenceRuleView rule, LocalDate baseDate, int months) {
        YearMonth target = YearMonth.from(baseDate).plusMonths(months);
        int day =
                "FIXED".equals(rule.cycleMode()) && rule.anchorDate() != null
                        ? rule.anchorDate().getDayOfMonth()
                        : baseDate.getDayOfMonth();
        return ScheduleCalendar.anchored(target, day);
    }
}
