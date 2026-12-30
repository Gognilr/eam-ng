package com.plant.eam.schedule.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.schedule.api.*;
import com.plant.eam.schedule.app.ScheduleService;
import com.plant.eam.schedule.spi.RuntimeProvider;
import com.plant.eam.schedule.support.ScheduleTestConfiguration;
import com.plant.eam.support.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

@DemoIntegrationTest
@Import(ScheduleTestConfiguration.class)
@org.springframework.test.context.bean.override.mockito.MockitoBean(
        types = com.plant.eam.schedule.spi.RuntimeProvider.class,
        enforceOverride = true,
        reset = org.springframework.test.context.bean.override.mockito.MockReset.NONE)
@DisplayName("AC-SCH-001 固定与浮动周期及先到条件")
class AC_SCH_001_MaintenanceCycleTest extends DemoScenarioSupport {
    @Autowired ScheduleService service;
    @Autowired RuntimeProvider runtime;
    @Autowired ScheduleTestConfiguration.ScheduleScenarioFixtures fixtures;

    @Test
    @DisplayName("AC-SCH-002 V01 任一先到、重复扫描与关单后累计实绩递推")
    void firstLimit() {
        fixtures.clearReceived();
        var today = LocalDate.now(clock);
        var id =
                service.upsertRule(
                        new RecurrenceRuleSpec(
                                "SCHEDULE_TEST",
                                UUID.randomUUID(),
                                "EQUIPMENT",
                                UUID.randomUUID(),
                                "TIME_OR_RUNTIME",
                                "FLOATING",
                                1,
                                "MONTH",
                                null,
                                new BigDecimal("500"),
                                null,
                                null,
                                null,
                                today.plusYears(1),
                                new BigDecimal("1500"),
                                false,
                                null,
                                true));
        fixtures.runtime(new BigDecimal("1499"));
        service.scanDue();
        assertThat(fixtures.received()).isEmpty();
        fixtures.runtime(new BigDecimal("1500"));
        service.scanDue();
        service.scanDue();
        assertThat(fixtures.received()).hasSize(1);
        var item = fixtures.received().getFirst();
        var wo = UUID.randomUUID();
        service.markGenerated(item.id(), "WO", wo);
        var at = OffsetDateTime.now(clock).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        for (int i = 0; i < 2; i++) service.markDone(item.id(), at, new BigDecimal("1510"));
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select next_due_runtime from sys.sch_rule where id=?",
                                BigDecimal.class,
                                id))
                .isEqualByComparingTo("2010");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select next_due_date from sys.sch_rule where id=?",
                                LocalDate.class,
                                id))
                .isEqualTo(today.plusMonths(1));
    }

    @Test
    @DisplayName("AC-SCHEDULE-001 V01 已到日期时，运行读数暂缺也只建立一次到期实例")
    void timeFirst() {
        fixtures.clearReceived();
        var owner = UUID.randomUUID();
        var device = UUID.randomUUID();
        service.upsertRule(
                new RecurrenceRuleSpec(
                        "SCHEDULE_TEST",
                        owner,
                        "EQUIPMENT",
                        device,
                        "TIME_OR_RUNTIME",
                        "FIXED",
                        1,
                        "MONTH",
                        null,
                        new BigDecimal("500"),
                        null,
                        null,
                        null,
                        LocalDate.now(clock),
                        new BigDecimal("1500"),
                        false,
                        null,
                        true));
        // 扫描还会读取其他规则。只有本台虚构设备缺读数，不影响上轮已关单的设备。
        org.mockito.Mockito.doReturn((BigDecimal) null)
                .when(runtime)
                .cumulativeHours(
                        org.mockito.Mockito.eq(device),
                        org.mockito.Mockito.any(OffsetDateTime.class));
        service.scanDue();
        service.scanDue();
        assertThat(fixtures.received()).filteredOn(v -> v.ownerId().equals(owner)).hasSize(1);
        org.mockito.Mockito.verify(runtime, org.mockito.Mockito.never())
                .cumulativeHours(
                        org.mockito.Mockito.eq(device),
                        org.mockito.Mockito.any(OffsetDateTime.class));
    }

    @Test
    @DisplayName("AC-SCH-001 固定周期延期不挪基准，浮动按完成日")
    void fixedAndFloating() {
        var today = LocalDate.now(clock);
        for (var mode : List.of("FIXED", "FLOATING")) {
            fixtures.clearReceived();
            var id =
                    service.upsertRule(
                            new RecurrenceRuleSpec(
                                    "SCHEDULE_TEST",
                                    UUID.randomUUID(),
                                    null,
                                    null,
                                    "TIME",
                                    mode,
                                    30,
                                    "DAY",
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    today.minusDays(10),
                                    null,
                                    false,
                                    null,
                                    true));
            service.scanDue();
            var due = fixtures.received().getFirst();
            service.defer(due.id(), today, "等待备件");
            service.markGenerated(due.id(), "WO", UUID.randomUUID());
            service.markDone(due.id(), OffsetDateTime.now(clock), null);
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select next_due_date from sys.sch_rule where id=?",
                                    LocalDate.class,
                                    id))
                    .isEqualTo(today.plusDays("FIXED".equals(mode) ? 20 : 30));
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select due_date from sys.sch_due where id=?",
                                    LocalDate.class,
                                    due.id()))
                    .isEqualTo(today.minusDays(10));
        }
    }
}
