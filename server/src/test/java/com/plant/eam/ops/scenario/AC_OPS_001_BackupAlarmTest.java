package com.plant.eam.ops.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.notify.api.NotifyApi;
import com.plant.eam.ops.app.BackupStatusService;
import com.plant.eam.support.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.security.core.context.*;

@DemoIntegrationTest
@Import(AC_OPS_001_BackupAlarmTest.TimeConfiguration.class)
class AC_OPS_001_BackupAlarmTest extends DemoScenarioSupport {
    @Autowired BackupStatusService backups;
    @Autowired NotifyApi notify;
    @Autowired MutableClock clock;
    @TempDir Path directory;

    @Test
    @DisplayName("AC-OPS-001 超过 26 小时无数据库成功备份，控制台告警且真实站内通知一次；WAL/未来状态不刷新，恢复后新周期再告警；非真实备份恢复验收")
    void overdueNoticesAreDurableAndOnlyDatabaseSuccessCounts() throws Exception {
        var users = createDemoUsers();
        grantUserPermission(users.authorUserId(), "ops:backup:view");
        jdbcTemplate.update(
                "update sys.cfg_param set value=? where code='ops.backup.status-dir'",
                directory.toString());
        var session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            status("old.json", "DB_FULL", clock.instant().minus(Duration.ofHours(27)), "OK");
            status("wal.json", "WAL_ARCHIVE", clock.instant().minusSeconds(60), "OK");
            status("future.json", "DB_FULL", clock.instant().plus(Duration.ofHours(1)), "OK");
            Files.writeString(directory.resolve("bad.json"), "{invalid}");
            backups.scan();
            assertThat(backups.state().overdue()).isTrue();
            assertThat(notify.messages(users.authorUserId(), 1, 100))
                    .filteredOn(m -> m.eventCode().equals("ops.backup.overdue"))
                    .hasSize(1);
            backups.scan();
            assertThat(notify.messages(users.authorUserId(), 1, 100))
                    .filteredOn(m -> m.eventCode().equals("ops.backup.overdue"))
                    .hasSize(1);
            status("recent.json", "DB_INCR", clock.instant().minusSeconds(30), "OK");
            backups.scan();
            assertThat(backups.state().overdue()).isFalse();
            clock.advance(Duration.ofHours(28));
            backups.scan();
            assertThat(backups.state().overdue()).isTrue();
            assertThat(notify.messages(users.authorUserId(), 1, 100))
                    .filteredOn(m -> m.eventCode().equals("ops.backup.overdue"))
                    .hasSize(2);
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select count(*) from sys.ops_backup_run", Integer.class))
                    .isEqualTo(4);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private void status(String name, String kind, Instant finished, String result)
            throws Exception {
        Files.writeString(
                directory.resolve(name),
                objectMapper.writeValueAsString(
                        Map.of(
                                "kind",
                                kind,
                                "startedAt",
                                finished.minusSeconds(10).toString(),
                                "finishedAt",
                                finished.toString(),
                                "status",
                                result,
                                "sizeBytes",
                                100,
                                "target",
                                "controlled-dev-backup",
                                "message",
                                "合成状态；不含生产信息")));
    }

    @TestConfiguration
    static class TimeConfiguration {
        @Bean
        @Primary
        MutableClock backupTestClock() {
            return new MutableClock();
        }
    }

    static class MutableClock extends Clock {
        private volatile Instant now = Instant.parse("2026-09-30T12:00:00Z");

        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        public Instant instant() {
            return now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }
    }
}
