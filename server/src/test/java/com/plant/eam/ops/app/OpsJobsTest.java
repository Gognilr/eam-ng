package com.plant.eam.ops.app;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskInstanceId;
import com.plant.eam.support.*;
import java.time.Duration;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;

@DemoIntegrationTest
class OpsJobsTest extends DemoScenarioSupport {
    @Autowired SchedulerClient scheduler;

    @Test
    @DisplayName("运维任务列表与手动排期权限；拒绝未知及一次性任务，保留既有 recurring 实例并持久记录请求")
    void manualRunReschedulesExistingRecurringInstanceOnly() throws Exception {
        var users = createDemoUsers();
        var session = login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(get("/api/v1/ops/jobs").session(session)).andExpect(status().isForbidden());
        grantUserPermission(users.authorUserId(), "ops:job:view");
        grantUserPermission(users.authorUserId(), "ops:job:run");
        jdbcTemplate.update("update sys.auth_version set version=version+1 where id=1");
        mockMvc.perform(get("/api/v1/ops/jobs").session(session)).andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/ops/jobs/unknown/actions/run").session(session).with(csrf()))
                .andExpect(status().isNotFound());
        mockMvc.perform(
                        post("/api/v1/ops/jobs/notify.repeat/actions/run")
                                .session(session)
                                .with(csrf()))
                .andExpect(status().isConflict());
        var instance = TaskInstanceId.of("org.qualification-expiry", "recurring");
        assertThat(scheduler.reschedule(instance, clock.instant().plus(Duration.ofHours(12))))
                .isTrue();
        mockMvc.perform(
                        post("/api/v1/ops/jobs/org.qualification-expiry/actions/run")
                                .session(session)
                                .with(csrf()))
                .andExpect(status().isAccepted());
        assertThat(scheduler.getScheduledExecutionsForTask("org.qualification-expiry")).hasSize(1);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.sch_manual_request where job_code='org.qualification-expiry'",
                                Integer.class))
                .isEqualTo(1);
    }
}
