package com.plant.eam.audit.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.audit.api.AuditLogFilter;
import com.plant.eam.audit.app.AuditHashService;
import com.plant.eam.audit.app.AuditQueryService;
import com.plant.eam.common.PageQuery;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@Import(AC_AUD_001_HashChainTest.AuditClockConfiguration.class)
class AC_AUD_001_HashChainTest extends PostgresTestSupport {
    @Autowired private AuditHashService audit;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private Clock clock;
    @Autowired private AuditQueryService queries;
    @Autowired private MockMvc mvc;

    @Test
    @DisplayName("AC-AUD-001 修改已封存日志正文能定位首个篡改编号")
    void locatesTamperedBody() {
        UUID id = append("test.body");
        audit.sealPending();
        assertThat(audit.verifyAll().valid()).isTrue();
        jdbc.update("update sys.aud_log set summary = ? where id = ?", "被修改", id);
        assertThat(audit.verifyAll().firstInvalidRecordId()).isEqualTo(id);
    }

    @Test
    @DisplayName("AC-AUD-001 新版哈希同时保护终端和 IP；未封存日志不是校验成功")
    void protectsDeviceAndReportsPending() {
        UUID id = append("test.device");
        assertThat(audit.verifyRange(null, null).complete()).isFalse();
        assertThat(audit.verifyRange(null, null).pendingRecords()).isPositive();
        audit.sealPending();
        assertThat(audit.verifyRange(null, null).valid()).isTrue();
        jdbc.update("update sys.aud_log set device_id = ? where id = ?", UUID.randomUUID(), id);
        assertThat(audit.verifyAll().firstInvalidRecordId()).isEqualTo(id);
    }

    @Test
    @DisplayName("AC-AUD-001 区间校验仍检查前驱，不能漏过区间外被篡改日志")
    void checksRangePredecessor() {
        UUID predecessor = append("test.prefix");
        UUID target = append("test.target");
        audit.sealPending();
        OffsetDateTime from =
                jdbc.queryForObject(
                        "select logged_at from sys.aud_log where id = ?",
                        OffsetDateTime.class,
                        target);
        assertThat(audit.verifyRange(from, null).checkedRecords()).isEqualTo(1);
        jdbc.update("update sys.aud_log set summary = ? where id = ?", "前驱被修改", predecessor);
        assertThat(audit.verifyRange(from, null).firstInvalidRecordId()).isEqualTo(predecessor);
    }

    @Test
    @DisplayName("AC-AUD-001 已保存日摘要不重写，删除链尾和修改摘要均能检出")
    void keepsDigestAndDetectsMissingTail() {
        UUID id = append("test.digest");
        OffsetDateTime previousDay = OffsetDateTime.now(clock).minusDays(3);
        jdbc.update("update sys.aud_log set logged_at = ? where id = ?", previousDay, id);
        audit.sealPending();
        assertThat(audit.verifyAll().valid()).isTrue();
        String original =
                jdbc.queryForObject(
                        "select last_hash from sys.aud_digest order by day limit 1", String.class);
        jdbc.update("update sys.aud_digest set record_count = record_count + 1");
        audit.sealPending();
        assertThat(
                        jdbc.queryForObject(
                                "select last_hash from sys.aud_digest order by day limit 1",
                                String.class))
                .isEqualTo(original);
        assertThat(audit.verifyRange(null, null).firstInvalidDigestDay()).isNotNull();
        jdbc.update("update sys.aud_digest set record_count = record_count - 1");
        jdbc.update("delete from sys.aud_log where id = ?", id);
        assertThat(audit.verifyRange(null, null).valid()).isFalse();
    }

    private UUID append(String action) {
        return audit.log(
                new AuditCommand(
                        "SYSTEM",
                        action,
                        "audit",
                        null,
                        null,
                        null,
                        null,
                        "测试审计",
                        Map.of("safe", true)));
    }

    @Test
    @DisplayName("AC-AUD-001 固定时钟下连续追加仍严格有序；查询使用半开区间与固定分页")
    void ordersSameClockAppendsAndFiltersQueries() {
        UUID first = append("test.query");
        UUID second = append("test.query");
        OffsetDateTime from =
                jdbc.queryForObject(
                        "select logged_at from sys.aud_log where id = ?",
                        OffsetDateTime.class,
                        first);
        OffsetDateTime to =
                jdbc.queryForObject(
                        "select logged_at from sys.aud_log where id = ?",
                        OffsetDateTime.class,
                        second);
        assertThat(to).isAfter(from);
        var result =
                queries.logs(
                        new AuditLogFilter(
                                from, to, "SYSTEM", "audit", "test.query", null, null, null),
                        new PageQuery(1, 1));
        assertThat(result.total()).isEqualTo(1);
        assertThat(result.items()).extracting(item -> item.id()).containsExactly(first);
        audit.sealPending();
        assertThat(audit.verifyAll().valid()).isTrue();
    }

    @Test
    @WithMockUser(authorities = "sys:audit:view")
    @DisplayName("AC-AUD-001 审计员可以查询日志与日摘要分页")
    void auditorCanQuery() throws Exception {
        append("test.http");
        mvc.perform(get("/api/v1/audit/logs").param("action", "test.http"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/v1/audit/digests")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("AC-AUD-001 固定旧版哈希凭据与新记录共链，旧哈希不重写")
    void preservesLegacyHashFixture() {
        // HEAD 旧算法使用 application.yml 的 NON_NULL 序列化，空字段不进入凭据。
        String legacyHash = "c447530d0777ef3ee4eddce3b052ce57011d3f9012dcd22cf8127ad30972babe";
        UUID legacy = UUID.fromString("00000000-0000-7000-8000-000000000001");
        jdbc.update(
                "insert into sys.aud_log(id,logged_at,category,action,module_code,summary,detail,hash,sealed_at,hash_version) values(?,'2026-09-29T00:00:00Z','SYSTEM','test.legacy','audit','legacy','{\"safe\":true}'::jsonb,?,'2026-09-29T00:01:00Z',1)",
                legacy,
                legacyHash);
        append("test.new-version");
        audit.sealPending();
        assertThat(audit.verifyAll().valid()).isTrue();
        assertThat(
                        jdbc.queryForObject(
                                "select hash from sys.aud_log where id = ?", String.class, legacy))
                .isEqualTo(legacyHash);
    }

    @Test
    @WithMockUser
    @DisplayName("AC-AUD-001 无审计权限的登录人不能查看日志和摘要")
    void refusesNonAuditor() throws Exception {
        mvc.perform(get("/api/v1/audit/logs")).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/audit/digests")).andExpect(status().isForbidden());
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class AuditClockConfiguration {
        @Bean
        @Primary
        Clock auditScenarioClock() {
            return Clock.fixed(Instant.parse("2026-09-30T02:00:00Z"), ZoneId.of("Asia/Shanghai"));
        }
    }
}
