package com.plant.eam.ops.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.ops.app.BackupStatusService;
import com.plant.eam.support.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.context.*;
import tools.jackson.databind.node.ObjectNode;

@DemoIntegrationTest
@org.springframework.transaction.annotation.Transactional
@Import(AC_OPS_001_BackupAlarmTest.TimeConfiguration.class)
@DisplayName("AC-OPS-001 计划日与全备制品证据")
class AC_OPS_001_PlannedBackupTest extends DemoScenarioSupport {
    @Autowired BackupStatusService backups;
    @Autowired AC_OPS_001_BackupAlarmTest.MutableClock clock;
    @TempDir Path directory;
    org.springframework.mock.web.MockHttpSession session;
    org.springframework.mock.web.MockHttpSession denied;

    @BeforeEach
    void start() throws Exception {
        var users = createDemoUsers();
        grantUserPermission(users.authorUserId(), "ops:backup:view");
        jdbcTemplate.update(
                "update sys.cfg_param set value=? where code='ops.backup.status-dir'",
                directory.toString());
        denied = login(users.approverUsername(), users.approverPassword());
        session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
    }

    @Test
    @DisplayName("AC-OPS-006 计划日证据只向备份查看岗返回，失败和增量不能补齐")
    void httpScope() throws Exception {
        var record = full("2026-09-30", 80);
        report(record);
        var failed = full("2026-09-30", 10).put("status", "FAILED");
        failed.remove(List.of("backupId", "backupManifestSha256", "verification"));
        report(failed);
        backups.scan();
        SecurityContextHolder.clearContext();
        var granted =
                mockMvc.perform(
                                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                        .get("/api/v1/ops/backups")
                                        .session(session)
                                        .param("limit", "1"))
                        .andReturn()
                        .getResponse();
        assertThat(granted.getStatus()).isEqualTo(200);
        var payload = objectMapper.readTree(granted.getContentAsString());
        assertThat(payload.path("state").path("dailyFull").path("runId").asText())
                .isEqualTo(record.path("runId").asText());
        assertThat(payload.path("runs").size()).isOne();
        assertThat(payload.path("runs").get(0).path("status").asText()).isEqualTo("FAILED");
        var blocked =
                mockMvc.perform(
                                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                        .get("/api/v1/ops/backups")
                                        .session(denied))
                        .andReturn()
                        .getResponse();
        assertThat(blocked.getStatus()).isEqualTo(403);
        assertThat(blocked.getContentAsString())
                .doesNotContain(
                        record.path("runId").asText(),
                        record.path("backupManifestSha256").asText());
    }

    @Test
    @DisplayName("AC-OPS-006 分类与隔离恢复回读只留受控摘要，范围重复、字节数不符及跨任务借证拒绝")
    void separateEvidence() throws Exception {
        var files =
                objectMapper
                        .createObjectNode()
                        .put("kind", "FILES")
                        .put("target", "online-files-2026")
                        .put("status", "OK")
                        .put("sizeBytes", 8)
                        .put("message", "不应转发的路径")
                        .put("startedAt", clock.instant().minusSeconds(30).toString())
                        .put("finishedAt", clock.instant().minusSeconds(12).toString());
        var scope = files.putArray("fileScope");
        var category =
                scope.addObject()
                        .put("fileCount", 1)
                        .put("sizeBytes", 8)
                        .put("categorySha256", "b".repeat(64))
                        .put("treeSha256", "d".repeat(64));
        report(files);
        report(files.deepCopy().put("sizeBytes", 9));
        report(files.deepCopy().put("kind", "DB_FULL"));
        scope.add(category.deepCopy());
        report(files.put("sizeBytes", 16));
        files.remove("fileScope");
        files.put("kind", "RESTORE_TEST").put("target", "isolated");
        var proof =
                files.putObject("restoreProof")
                        .put("backupId", "20260929-1200-full")
                        .put("chainLength", 1)
                        .put("releasePackageSha256", "a".repeat(64))
                        .put("backupManifestSha256", "c".repeat(64));
        report(files);
        proof.put("chainLength", 2);
        report(files);
        proof.put("backupId", "20260929-1300-incr").put("chainLength", "2");
        report(files);
        assertThat(state().path("overdue").asBoolean()).isTrue();
        backups.scan();
        assertThat(backups.runs(20))
                .hasSize(2)
                .extracting(run -> run.message())
                .containsExactlyInAnyOrder(
                        "在线文件 2026 年 · 1 个分类 · 1 个文件", "结构核验 20260929-1200-full · 1 份备份");
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    ObjectNode full(String day, int age) {
        var at = clock.instant().minusSeconds(age);
        return objectMapper
                .createObjectNode()
                .put("kind", "DB_FULL")
                .put("startedAt", at.minusSeconds(10).toString())
                .put("finishedAt", at.toString())
                .put("sizeBytes", 80)
                .put("status", "OK")
                .put("target", "fiction")
                .put("runId", UUID.randomUUID().toString())
                .put("plannedDay", day)
                .put(
                        "backupId",
                        java.time.format.DateTimeFormatter.ofPattern("uuuuMMdd-HHmm")
                                        .withZone(ZoneId.of("Asia/Shanghai"))
                                        .format(at.minusSeconds(10))
                                + "-full")
                .put(
                        "backupManifestSha256",
                        UUID.randomUUID().toString().replace("-", "").repeat(2))
                .put("verification", "PG_VERIFYBACKUP");
    }

    void report(ObjectNode node) throws Exception {
        Files.writeString(directory.resolve(UUID.randomUUID() + ".json"), node.toString());
    }

    ObjectNode state() {
        backups.scan();
        return objectMapper.valueToTree(backups.state());
    }

    @Test
    @DisplayName("AC-OPS-001 旧成功或不全证据不能消警；有效补跑只刷新实际时限")
    void legacyAndCatchup() throws Exception {
        var legacy = full("2026-09-30", 300);
        legacy.remove(
                List.of("runId", "plannedDay", "verification", "backupManifestSha256", "backupId"));
        report(legacy);
        report(full("2026-09-30", 400).put("verification", "UNVERIFIED"));
        report(full("2026-09-30", 500).put("backupManifestSha256", "bad"));
        report(full("2026-10-01", 600));
        assertThat(state().path("overdue").asBoolean()).isTrue();
        report(full("2026-09-29", 100));
        var checked = state();
        assertThat(checked.path("overdue").asBoolean()).isFalse();
        assertThat(checked.path("evaluatedDay").asText()).isEqualTo("2026-09-30");
        assertThat(checked.hasNonNull("dailyFull")).isFalse();
        report(full(null, 20));
        assertThat(state().hasNonNull("dailyFull")).isFalse();
        assertThat(backups.state().lastSuccess().toInstant())
                .isEqualTo(clock.instant().minusSeconds(20));
    }

    @Test
    @DisplayName("AC-OPS-001 计划日证据独立于最近100条，执行号冲突待核")
    void dayBeyondPage() throws Exception {
        var daily = full("2026-09-30", 3600);
        report(daily);
        for (int i = 0; i < 101; i++) {
            var other = full(null, i).put("kind", "DB_INCR");
            other.remove(
                    List.of(
                            "runId",
                            "plannedDay",
                            "verification",
                            "backupManifestSha256",
                            "backupId"));
            report(other);
        }
        var proof = state().path("dailyFull");
        assertThat(proof.path("runId").asText()).isEqualTo(daily.path("runId").asText());
        assertThat(proof.path("backupId").asText()).isEqualTo(daily.path("backupId").asText());
        assertThat(backups.runs(100)).hasSize(100).allMatch(r -> "DB_INCR".equals(r.kind()));
        report(full("2026-09-30", 700).put("runId", daily.path("runId").asText()));
        assertThat(state().hasNonNull("dailyFull")).isFalse();
    }
}
