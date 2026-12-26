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
    @DisplayName("AC-OPS-001 超过 26 小时无数据库成功全备，控制台告警且真实站内通知一次；WAL/未来状态不刷新，恢复后新周期再告警；非真实备份恢复验收")
    void overdueNoticesAreDurableAndOnlyFullDatabaseSuccessCounts() throws Exception {
        var users = createDemoUsers();
        grantUserPermission(users.authorUserId(), "ops:backup:view");
        jdbcTemplate.update(
                "update sys.cfg_param set value=? where code='ops.backup.status-dir'",
                directory.toString());
        var session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            // Q-630：先核对无全备的情形。单独入账的增量、恢复及文件报告均不能消警。
            status("only-incr.json", "DB_INCR", clock.instant().minus(Duration.ofHours(30)), "OK");
            backups.scan();
            assertThat(backups.state().lastSuccess()).isNull();
            assertThat(backups.state().overdue()).isTrue();
            status("failed.json", "DB_FULL", clock.instant().minusSeconds(5), "FAILED");
            status("files.json", "FILES", clock.instant().minusSeconds(4), "OK");
            status("restore.json", "RESTORE_TEST", clock.instant().minusSeconds(3), "OK");
            Files.writeString(
                    directory.resolve("missing.json"),
                    "{\"kind\":\"DB_FULL\",\"startedAt\":\"2026-09-30T10:00:00Z\",\"status\":\"OK\"}");
            backups.scan();
            assertThat(backups.state().lastSuccess()).isNull();
            assertThat(backups.state().overdue()).isTrue();
            status("old.json", "DB_FULL", clock.instant().minus(Duration.ofHours(27)), "OK");
            status("wal.json", "WAL_ARCHIVE", clock.instant().minusSeconds(60), "OK");
            status("future.json", "DB_FULL", clock.instant().plus(Duration.ofDays(5)), "OK");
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
            assertThat(backups.state().overdue()).isTrue();
            assertThat(backups.state().lastSuccess().toInstant())
                    .isEqualTo(clock.instant().minus(Duration.ofHours(27)));
            clock.advance(Duration.ofHours(21));
            status(
                    "another-incr.json",
                    "DB_INCR",
                    clock.instant().minus(Duration.ofHours(1)),
                    "OK");
            backups.scan();
            assertThat(backups.state().overdue()).isTrue();
            assertThat(backups.state().lastSuccess().toInstant())
                    .isEqualTo(clock.instant().minus(Duration.ofHours(48)));
            assertThat(notify.messages(users.authorUserId(), 1, 100))
                    .filteredOn(m -> m.eventCode().equals("ops.backup.overdue"))
                    .hasSize(1);
            Instant full = clock.instant();
            status("recovered.json", "DB_FULL", full, "OK");
            backups.scan();
            assertThat(backups.state().overdue()).isFalse();
            assertThat(backups.state().lastSuccess().toInstant()).isEqualTo(full);
            clock.advance(Duration.ofDays(1));
            status("today-failed.json", "DB_FULL", clock.instant().minusSeconds(60), "FAILED");
            status("today-incr.json", "DB_INCR", clock.instant(), "OK");
            backups.scan();
            assertThat(backups.state().overdue()).isFalse();
            assertThat(backups.state().lastSuccess().toInstant()).isEqualTo(full);
            assertThat(backups.runs(100))
                    .filteredOn(
                            run ->
                                    run.kind().equals("DB_FULL")
                                            && run.startedAt().toInstant().isAfter(full))
                    .extracting(run -> run.status())
                    .containsExactly("FAILED");
            jdbcTemplate.update(
                    "update sys.cfg_param set value='1439' where code='ops.backup.max-age-min'");
            assertThat(backups.state().overdue()).isTrue();
            jdbcTemplate.update(
                    "update sys.cfg_param set value='1560' where code='ops.backup.max-age-min'");
            clock.advance(Duration.ofHours(2));
            assertThat(backups.state().overdue()).isFalse();
            clock.advance(Duration.ofSeconds(1));
            assertThat(backups.state().overdue()).isTrue();
            try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
                var first = pool.submit(backups::scan);
                var second = pool.submit(backups::scan);
                first.get(30, java.util.concurrent.TimeUnit.SECONDS);
                second.get(30, java.util.concurrent.TimeUnit.SECONDS);
            }
            clock.advance(Duration.ofHours(2).minusSeconds(1));
            backups.scan();
            assertThat(backups.state().overdue()).isTrue();
            assertThat(notify.messages(users.authorUserId(), 1, 100))
                    .filteredOn(m -> m.eventCode().equals("ops.backup.overdue"))
                    .hasSize(2);
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select count(*) from sys.ops_backup_run", Integer.class))
                    .isEqualTo(11);
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select count(*) from sys.ntf_message where recipient_id=? and event_code='ops.backup.overdue'",
                                    Integer.class,
                                    users.approverUserId()))
                    .isZero();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private void status(String name, String kind, Instant finished, String result)
            throws Exception {
        // Q-639 原七组时限和通知断言保留，成功全备夹具附同次制品及校验依据。
        if ("DB_FULL".equals(kind) && "OK".equals(result)) {
            var at = finished.minusSeconds(10);
            var zone = ZoneId.of("Asia/Shanghai");
            var report =
                    objectMapper
                            .createObjectNode()
                            .put("kind", kind)
                            .put("status", result)
                            .put("target", "controlled-dev-backup")
                            .put("startedAt", at.toString())
                            .put("finishedAt", finished.toString())
                            .put("sizeBytes", 100)
                            .put("plannedDay", at.atZone(zone).toLocalDate().toString())
                            .put("runId", UUID.randomUUID().toString())
                            .put(
                                    "backupId",
                                    java.time.format.DateTimeFormatter.ofPattern("uuuuMMdd-HHmm")
                                                    .withZone(zone)
                                                    .format(at)
                                            + "-full")
                            .put(
                                    "backupManifestSha256",
                                    UUID.randomUUID().toString().replace("-", "").repeat(2))
                            .put("verification", "PG_VERIFYBACKUP");
            Files.writeString(directory.resolve(name), report.toString());
            return;
        }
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
