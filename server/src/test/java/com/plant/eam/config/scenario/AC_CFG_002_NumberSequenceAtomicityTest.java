package com.plant.eam.config.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.plant.eam.config.api.NumberingApi;
import com.plant.eam.support.DemoProductionTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;

@DemoProductionTest
@Import(AC_CFG_002_NumberSequenceAtomicityTest.ClockTestConfiguration.class)
@DisplayName("AC-CFG-002 并发取号不重复且年度切换从一开始")
class AC_CFG_002_NumberSequenceAtomicityTest extends DemoScenarioSupport {

    private static final String RULE_CODE =
            "TEST_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    private static final String DATE_ONLY_RULE_CODE =
            "TEST_DATE_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private NumberingApi numberingApi;
    @Autowired private MutableClock clock;

    @Test
    void concurrentNumbersAreUniqueAndYearResetStartsAtOne() throws Exception {
        jdbcTemplate.update(
                "insert into sys.cfg_number_rule (code, name, segments, enabled) values (?, '测试编号', ?::jsonb, true)",
                RULE_CODE,
                "[{\"type\":\"TEXT\",\"value\":\"WO-\"},{\"type\":\"DATE\",\"format\":\"yyyy\"},{\"type\":\"TEXT\",\"value\":\"-\"},{\"type\":\"SEQ\",\"width\":6,\"reset\":\"YEAR\"}]");
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> nextAfter(start));
            var second = executor.submit(() -> nextAfter(start));
            start.countDown();
            Set<String> numbers = Set.of(first.get(), second.get());
            assertThat(numbers).containsExactlyInAnyOrder("WO-2026-000001", "WO-2026-000002");
        }

        clock.setInstant(Instant.parse("2027-01-01T00:00:01+08:00"));
        assertThat(numberingApi.next(RULE_CODE, Map.of())).isEqualTo("WO-2027-000001");
    }

    @Test
    void dateOnlyRuleCanPreviewAndAllocateWithoutCreatingSequence() {
        jdbcTemplate.update(
                "insert into sys.cfg_number_rule (code, name, segments, enabled) values (?, '月报', ?::jsonb, true)",
                DATE_ONLY_RULE_CODE,
                "[{\"type\":\"TEXT\",\"value\":\"YB-\"},{\"type\":\"DATE\",\"format\":\"yyyyMM\"}]");

        assertThat(numberingApi.preview(DATE_ONLY_RULE_CODE, Map.of())).isEqualTo("YB-202612");
        assertThat(numberingApi.next(DATE_ONLY_RULE_CODE, Map.of())).isEqualTo("YB-202612");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.cfg_number_seq where rule_code = ?",
                                Integer.class,
                                DATE_ONLY_RULE_CODE))
                .isZero();
    }

    @Test
    @WithMockUser(authorities = "sys:config:edit")
    void rejectsMoreThanOneSequenceSegment() throws Exception {
        var result =
                mockMvc.perform(
                                post("/api/v1/config/number-rules")
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "code",
                                                                "TEST_MULTI_SEQ",
                                                                "name",
                                                                "多流水段测试",
                                                                "enabled",
                                                                true,
                                                                "segments",
                                                                java.util.List.of(
                                                                        Map.of(
                                                                                "type", "SEQ",
                                                                                "width", 2,
                                                                                "reset", "YEAR"),
                                                                        Map.of(
                                                                                "type", "TEXT",
                                                                                "value", "-"),
                                                                        Map.of(
                                                                                "type", "SEQ",
                                                                                "width", 2,
                                                                                "reset",
                                                                                        "YEAR"))))))
                        .andReturn();
        assertThat(result.getResponse().getStatus())
                .as(
                        "response=%s; exception=%s",
                        result.getResponse().getContentAsString(), result.getResolvedException())
                .isEqualTo(422);
    }

    @Test
    @WithMockUser(authorities = "sys:config:edit")
    void rejectsRuleWithoutSequenceOrDateSegment() throws Exception {
        var result =
                mockMvc.perform(
                                post("/api/v1/config/number-rules")
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "code",
                                                                "TEST_STATIC_RULE",
                                                                "name",
                                                                "静态编号测试",
                                                                "enabled",
                                                                true,
                                                                "segments",
                                                                java.util.List.of(
                                                                        Map.of(
                                                                                "type", "TEXT",
                                                                                "value", "固定值"))))))
                        .andReturn();
        assertThat(result.getResponse().getStatus())
                .as(
                        "response=%s; exception=%s",
                        result.getResponse().getContentAsString(), result.getResolvedException())
                .isEqualTo(422);
    }

    private String nextAfter(CountDownLatch start) {
        try {
            start.await();
            return numberingApi.next(RULE_CODE, Map.of());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ClockTestConfiguration {
        @Bean
        @Primary
        MutableClock configScenarioClock() {
            return new MutableClock(
                    Instant.parse("2026-12-31T23:59:59+08:00"), ZoneId.of("Asia/Shanghai"));
        }
    }

    static final class MutableClock extends Clock {
        private volatile Instant instant;
        private final ZoneId zone;

        MutableClock(Instant instant, ZoneId zone) {
            this.instant = instant;
            this.zone = zone;
        }

        void setInstant(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
