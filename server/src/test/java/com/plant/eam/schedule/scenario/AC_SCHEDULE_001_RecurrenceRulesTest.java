package com.plant.eam.schedule.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.schedule.api.DueItem;
import com.plant.eam.schedule.api.RecurrenceRuleSpec;
import com.plant.eam.schedule.api.ScheduleApi;
import com.plant.eam.schedule.app.ScheduleService;
import com.plant.eam.schedule.support.ScheduleTestConfiguration;
import com.plant.eam.schedule.support.ScheduleTestConfiguration.ScheduleScenarioFixtures;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

@DemoIntegrationTest
@Import(ScheduleTestConfiguration.class)
@org.springframework.test.context.bean.override.mockito.MockitoBean(
        types = com.plant.eam.schedule.spi.RuntimeProvider.class,
        enforceOverride = true,
        reset = org.springframework.test.context.bean.override.mockito.MockReset.NONE)
class AC_SCHEDULE_001_RecurrenceRulesTest extends DemoScenarioSupport {

    @Autowired private ScheduleApi scheduleApi;
    @Autowired private ScheduleService scheduleService;
    @Autowired private ScheduleScenarioFixtures fixtures;

    @Test
    @DisplayName("AC-SCHEDULE-001 时间、运行小时、固定日历及到期状态按规则推进")
    void scanAndAdvanceRules() throws Exception {
        fixtures.clearReceived();
        fixtures.runtime(new BigDecimal("295.0"));
        UUID calendarOwner = UUID.randomUUID();
        UUID runtimeOwner = UUID.randomUUID();
        UUID combinedOwner = UUID.randomUUID();
        UUID skippedOwner = UUID.randomUUID();
        UUID pausedOwner = UUID.randomUUID();
        LocalDate calendarAnchor = LocalDate.of(2026, 1, 31);
        LocalDate today = LocalDate.now(clock);

        UUID calendarRule =
                scheduleApi.upsertRule(
                        new RecurrenceRuleSpec(
                                "SCHEDULE_TEST",
                                calendarOwner,
                                null,
                                null,
                                "TIME",
                                "FIXED",
                                null,
                                null,
                                objectMapper.readTree("{\"months\":[2,4]}"),
                                null,
                                null,
                                null,
                                calendarAnchor,
                                calendarAnchor,
                                null,
                                false,
                                null,
                                true));
        UUID runtimeRule =
                scheduleApi.upsertRule(
                        runtimeRule(runtimeOwner, "RUNTIME", new BigDecimal("200.0"), null));
        UUID combinedRule =
                scheduleApi.upsertRule(
                        runtimeRule(
                                combinedOwner,
                                "TIME_OR_RUNTIME",
                                new BigDecimal("300.0"),
                                today.plusYears(3)));
        UUID skippedRule =
                scheduleApi.upsertRule(
                        intervalRule(skippedOwner, today.minusDays(20), 2, "WEEK", false, null));
        UUID pausedRule =
                scheduleApi.upsertRule(
                        intervalRule(pausedOwner, today.minusDays(10), 1, "WEEK", true, "设备停用"));

        assertThat(scheduleService.scanDue()).isEqualTo(4);
        List<DueItem> dueItems = fixtures.received();
        assertThat(dueItems).hasSize(4);
        assertThat(dueItems)
                .extracting(DueItem::ownerId)
                .contains(calendarOwner, runtimeOwner, combinedOwner, skippedOwner);
        assertThat(scheduleApi.upcoming("SCHEDULE_TEST", today.plusYears(5)))
                .noneMatch(due -> due.ruleId().equals(pausedRule));

        DueItem calendarDue =
                dueItems.stream()
                        .filter(item -> item.ownerId().equals(calendarOwner))
                        .findFirst()
                        .orElseThrow();
        scheduleApi.defer(calendarDue.id(), today.plusDays(5), "延期至检修窗口");
        scheduleApi.markGenerated(calendarDue.id(), "PM_TASK", UUID.randomUUID());
        scheduleApi.markDone(calendarDue.id(), OffsetDateTime.now(clock), null);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select on_time from sys.sch_due where id = ?",
                                Boolean.class,
                                calendarDue.id()))
                .isFalse();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select next_due_date from sys.sch_rule where id = ?",
                                LocalDate.class,
                                calendarRule))
                .isEqualTo(LocalDate.of(2026, 2, 28));
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select deferred_to from sys.sch_due where id = ?",
                                LocalDate.class,
                                calendarDue.id()))
                .isEqualTo(today.plusDays(5));

        DueItem runtimeDue =
                dueItems.stream()
                        .filter(item -> item.ownerId().equals(runtimeOwner))
                        .findFirst()
                        .orElseThrow();
        scheduleApi.markGenerated(runtimeDue.id(), "PM_TASK", UUID.randomUUID());
        scheduleApi.markDone(runtimeDue.id(), OffsetDateTime.now(clock), new BigDecimal("200.0"));
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select on_time from sys.sch_due where id = ?",
                                Boolean.class,
                                runtimeDue.id()))
                .isTrue();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select next_due_runtime from sys.sch_rule where id = ?",
                                BigDecimal.class,
                                runtimeRule))
                .isEqualByComparingTo("300.0");

        DueItem combinedDue =
                dueItems.stream()
                        .filter(item -> item.ownerId().equals(combinedOwner))
                        .findFirst()
                        .orElseThrow();
        scheduleApi.markGenerated(combinedDue.id(), "PM_TASK", UUID.randomUUID());
        scheduleApi.markDone(combinedDue.id(), OffsetDateTime.now(clock), null);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select on_time from sys.sch_due where id = ?",
                                Boolean.class,
                                combinedDue.id()))
                .isNull();

        DueItem skippedDue =
                dueItems.stream()
                        .filter(item -> item.ownerId().equals(skippedOwner))
                        .findFirst()
                        .orElseThrow();
        scheduleApi.skip(skippedDue.id(), "本周期已取消");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select next_due_date from sys.sch_rule where id = ?",
                                LocalDate.class,
                                skippedRule))
                .isEqualTo(today.minusDays(6));

        LocalDate adjustedDate = today.plusMonths(9);
        scheduleApi.setNextDue(calendarRule, adjustedDate, "检验报告调整到期日");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select next_due_date from sys.sch_rule where id = ?",
                                LocalDate.class,
                                calendarRule))
                .isEqualTo(adjustedDate);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.aud_log where module_code = 'schedule' and action = 'SCHEDULE_SET_NEXT_DUE' and detail::text like ?",
                                Integer.class,
                                "%检验报告调整到期日%"))
                .isEqualTo(1);
    }

    private RecurrenceRuleSpec runtimeRule(
            UUID ownerId, String trigger, BigDecimal nextRuntime, LocalDate nextDate) {
        return new RecurrenceRuleSpec(
                "SCHEDULE_TEST",
                ownerId,
                "EQUIPMENT",
                UUID.randomUUID(),
                trigger,
                "FIXED",
                nextDate == null ? null : 1,
                nextDate == null ? null : "YEAR",
                null,
                new BigDecimal("100.0"),
                new BigDecimal("10.0"),
                null,
                null,
                nextDate,
                nextRuntime,
                false,
                null,
                true);
    }

    private RecurrenceRuleSpec intervalRule(
            UUID ownerId,
            LocalDate nextDate,
            int interval,
            String unit,
            boolean paused,
            String pauseReason) {
        return new RecurrenceRuleSpec(
                "SCHEDULE_TEST",
                ownerId,
                null,
                null,
                "TIME",
                "FLOATING",
                interval,
                unit,
                null,
                null,
                null,
                null,
                null,
                nextDate,
                null,
                paused,
                pauseReason,
                true);
    }
}
