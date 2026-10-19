package com.plant.eam.schedule.app;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.support.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@DemoIntegrationTest
class ManualJobClaimsTest extends DemoScenarioSupport {
    @Autowired ManualJobClaims claims;
    @MockitoSpyBean ScheduleJobLogService logs;

    @Test
    @DisplayName("手动请求消费和执行日志同事务；日志失败保留 PENDING，撤权请求留存 SKIPPED 判据")
    void logFailureRollsBackConsumption() {
        var users = createDemoUsers();
        var requestId = java.util.UUID.randomUUID();
        jdbcTemplate.update(
                "insert into sys.sch_manual_request(id,job_code,actor_id,status) values (?,?,?,'PENDING')",
                requestId,
                "org.qualification-expiry",
                users.authorUserId());
        doThrow(new DataAccessResourceFailureException("受控日志写入失败"))
                .when(logs)
                .start("org.qualification-expiry", true);
        assertThatThrownBy(() -> claims.startExecution("org.qualification-expiry", true))
                .isInstanceOf(DataAccessResourceFailureException.class);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select status from sys.sch_manual_request where id=?",
                                String.class,
                                requestId))
                .isEqualTo("PENDING");
        reset(logs);
        var execution = claims.startExecution("org.qualification-expiry", true);
        assertThat(execution.allowed()).isFalse();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select status from sys.sch_manual_request where id=?",
                                String.class,
                                requestId))
                .isEqualTo("CONSUMED");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select manual from sys.sch_job_log where id=?",
                                Boolean.class,
                                execution.logId()))
                .isTrue();
    }
}
