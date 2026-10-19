package com.plant.eam.ops.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.github.kagkarlsson.scheduler.Scheduler;
import com.github.kagkarlsson.scheduler.task.TaskInstance;
import com.github.kagkarlsson.scheduler.task.TaskInstanceId;
import com.plant.eam.common.security.MaintenanceGate;
import com.plant.eam.ops.app.OpsMaintenanceGate;
import com.plant.eam.schedule.app.ScheduleMaintenanceRecovery;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;

@DemoIntegrationTest
@TestPropertySource(properties = "eam.security.trusted-proxies=127.0.0.1")
@TestMethodOrder(OrderAnnotation.class)
class AC_OPS_004_MaintenanceGateTest extends DemoScenarioSupport {

    private static UUID noticeId;
    private static UUID pendingTaskId;
    private static String terminalFingerprint;
    private static MockHttpSession managerSession;

    @Autowired private MaintenanceGate maintenanceGate;
    @Autowired private Scheduler scheduler;

    @Test
    @Order(1)
    @DisplayName("AC-OPS-004 维护开始封写、暂停调度并排空已准入操作；保留待执行的一次性任务")
    void beginMaintenanceClosesWritesPausesSchedulerAndDrainsExistingWork() throws Exception {
        var users = createDemoUsers();
        grantUserPermission(users.authorUserId(), "ops:maintenance:manage");
        grantUserPermission(users.authorUserId(), "ops:health:view");
        grantUserPermission(users.authorUserId(), "ops:job:view");
        grantUserPermission(users.authorUserId(), "ops:job:run");
        managerSession = login(users.authorUsername(), users.authorPassword());
        terminalFingerprint = registerMaintenanceTestTerminal();

        var create =
                mockMvc.perform(
                                post("/api/v1/ops/maintenance-notices")
                                        .session(managerSession)
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(noticeRequest()))
                        .andExpect(status().isCreated())
                        .andReturn();
        noticeId =
                UUID.fromString(
                        objectMapper
                                .readTree(create.getResponse().getContentAsString())
                                .path("notice")
                                .path("id")
                                .asString());
        jdbcTemplate.update(
                "update sys.ops_maintenance_notice set created_at=created_at-interval '11 minutes', planned_start_at=planned_start_at-interval '16 minutes' where id=?",
                noticeId);

        pendingTaskId = UUID.randomUUID();
        var schedulerTaskId = TaskInstanceId.of("notify.repeat", pendingTaskId.toString());
        assertThat(
                        scheduler.scheduleIfNotExists(
                                new TaskInstance<>("notify.repeat", pendingTaskId.toString()),
                                clock.instant().plus(Duration.ofHours(2))))
                .isTrue();
        assertThat(scheduler.getScheduledExecution(schedulerTaskId)).isPresent();

        var lease = maintenanceGate.tryAcquireWrite();
        assertThat(lease).isNotNull();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> start =
                    executor.submit(
                            () ->
                                    mockMvc.perform(
                                                    post(
                                                                    "/api/v1/ops/maintenance-notices/{id}/actions/start",
                                                                    noticeId)
                                                            .session(managerSession)
                                                            .with(csrf())
                                                            .contentType(MediaType.APPLICATION_JSON)
                                                            .content(
                                                                    objectMapper.writeValueAsString(
                                                                            Map.of("version", 0))))
                                            .andReturn());

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while ((maintenanceGate.isOpen() || !scheduler.getSchedulerState().isPaused())
                    && !start.isDone()
                    && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            if (start.isDone()) {
                MvcResult earlyResponse = start.get();
                assertThat(earlyResponse.getResponse().getStatus())
                        .withFailMessage(
                                "维护开始请求提前结束：HTTP %s，响应：%s"
                                        .formatted(
                                                earlyResponse.getResponse().getStatus(),
                                                earlyResponse.getResponse().getContentAsString()))
                        .isEqualTo(200);
            }
            assertThat(maintenanceGate.isOpen()).isFalse();
            assertThat(scheduler.getSchedulerState().isPaused()).isTrue();
            assertThat(start.isDone()).isFalse();

            mockMvc.perform(
                            post("/api/v1/demo/requests")
                                    .session(managerSession)
                                    .with(csrf())
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            objectMapper.writeValueAsString(
                                                    Map.of(
                                                            "title", "维护期间拒绝写入",
                                                            "description", "不得开始新业务写入",
                                                            "approverUserId",
                                                                    users.approverUserId()))))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("OPS-006"));

            mockMvc.perform(
                            post("/api/v1/integration/inbound/unconfigured/operation")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{}"))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("OPS-006"));

            mockMvc.perform(
                            post("/mapi/v1/sync/push")
                                    .with(
                                            request -> {
                                                request.setRemoteAddr("127.0.0.1");
                                                return request;
                                            })
                                    .header("X-Client-Cert-Fingerprint", terminalFingerprint)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"ops\":[]}"))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("OPS-006"));

            // Q-410：实际HTTP读取封闭动作；随后动作请求仍由准入拒绝，不写手动排期。
            var jobList =
                    mockMvc.perform(get("/api/v1/ops/jobs").session(managerSession))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$").isArray())
                            .andExpect(jsonPath("$[*].availableActions[*]").isEmpty())
                            .andReturn();
            var listedJobs = objectMapper.readTree(jobList.getResponse().getContentAsByteArray());
            assertThat(listedJobs.size()).isPositive();
            String listedCode = listedJobs.get(0).get("code").asText();
            Integer manualRequests =
                    jdbcTemplate.queryForObject(
                            "select count(*) from sys.sch_manual_request", Integer.class);
            mockMvc.perform(
                            post("/api/v1/ops/jobs/{code}/actions/run", listedCode)
                                    .session(managerSession)
                                    .with(csrf()))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("OPS-006"));
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select count(*) from sys.sch_manual_request", Integer.class))
                    .isEqualTo(manualRequests);
            mockMvc.perform(get("/api/v1/ops/health").session(managerSession))
                    .andExpect(status().isOk());
            mockMvc.perform(get("/api/v1/ops/maintenance-notices/current").session(managerSession))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.current.id").value(noticeId.toString()));
            assertThat(scheduler.getScheduledExecution(schedulerTaskId)).isPresent();
            assertThat(start.isDone()).isFalse();

            lease.close();
            lease = null;
            var started = start.get(15, TimeUnit.SECONDS);
            assertThat(started.getResponse().getStatus()).isEqualTo(200);
            assertThat(maintenanceGate.isOpen()).isFalse();
            assertThat(scheduler.getSchedulerState().isPaused()).isTrue();
            assertThat(scheduler.getScheduledExecution(schedulerTaskId)).isPresent();
        } finally {
            if (lease != null) lease.close();
            executor.shutdownNow();
        }
    }

    @Test
    @Order(2)
    @DisplayName("AC-OPS-004 启动恢复组件从 started 公告恢复维护闸门并暂停调度")
    void restartRestoresGateUntilAuthorizedCompletion() throws Exception {
        assertThat(noticeId).isNotNull();
        assertThat(maintenanceGate.isOpen()).isFalse();
        assertThat(scheduler.getSchedulerState().isPaused()).isTrue();

        Scheduler restartedScheduler = mock(Scheduler.class);
        try (var restartedContext = new AnnotationConfigApplicationContext()) {
            restartedContext.registerBean(
                    "jdbcTemplate",
                    org.springframework.jdbc.core.JdbcTemplate.class,
                    () -> jdbcTemplate);
            restartedContext.registerBean("scheduler", Scheduler.class, () -> restartedScheduler);
            restartedContext.register(OpsMaintenanceGate.class, ScheduleMaintenanceRecovery.class);
            restartedContext.refresh();

            var restoredGate = restartedContext.getBean(MaintenanceGate.class);
            assertThat(restoredGate.isOpen()).isFalse();
            verify(restartedScheduler).pause();
        }

        var schedulerTaskId = TaskInstanceId.of("notify.repeat", pendingTaskId.toString());
        assertThat(scheduler.getScheduledExecution(schedulerTaskId)).isPresent();

        mockMvc.perform(
                        get("/mapi/v1/ops/maintenance-notices/current")
                                .with(
                                        request -> {
                                            request.setRemoteAddr("127.0.0.1");
                                            return request;
                                        })
                                .header("X-Client-Cert-Fingerprint", terminalFingerprint))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current.id").value(noticeId.toString()));

        var users = createDemoUsers();
        grantUserPermission(users.authorUserId(), "ops:maintenance:manage");
        grantUserPermission(users.authorUserId(), "demo:request:create");
        var session = login(users.authorUsername(), users.authorPassword());

        mockMvc.perform(
                        post("/api/v1/demo/requests")
                                .session(session)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "title", "重启后仍拒绝写入",
                                                        "description", "维护仍在进行",
                                                        "approverUserId", users.approverUserId()))))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("OPS-006"));

        int version =
                jdbcTemplate.queryForObject(
                        "select version from sys.ops_maintenance_notice where id=?",
                        Integer.class,
                        noticeId);
        scheduler.cancel(schedulerTaskId);
        assertThat(scheduler.getScheduledExecution(schedulerTaskId)).isEmpty();
        mockMvc.perform(
                        post("/api/v1/ops/maintenance-notices/{id}/actions/complete", noticeId)
                                .session(session)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of("version", version))))
                .andExpect(status().isOk());

        assertThat(maintenanceGate.isOpen()).isTrue();
        assertThat(scheduler.getSchedulerState().isPaused()).isFalse();
        assertThat(scheduler.getScheduledExecution(schedulerTaskId)).isEmpty();
    }

    private String noticeRequest() throws Exception {
        return objectMapper.writeValueAsString(
                Map.of(
                        "title", "计划维护",
                        "plannedStartAt", clock.instant().plus(Duration.ofMinutes(15)).toString(),
                        "expectedEndAt", clock.instant().plus(Duration.ofMinutes(45)).toString(),
                        "expectedImpact", "系统维护期间暂停写入。",
                        "securityNote", "维护结束后重新登录。"));
    }

    private String registerMaintenanceTestTerminal() {
        UUID orgId = UUID.randomUUID();
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String typeCode = "TM_" + suffix;
        String unitCode = "UM_" + suffix;
        jdbcTemplate.update(
                "insert into sys.org_type (id, code, name) values (?, ?, ?)",
                UUID.randomUUID(),
                typeCode,
                typeCode);
        jdbcTemplate.update(
                "insert into sys.org_unit (id, parent_id, path, depth, code, name, type_code, status) values (?, null, ?, 1, ?, ?, ?, 'ACTIVE')",
                orgId,
                "/" + orgId + "/",
                unitCode,
                unitCode,
                typeCode);
        UUID deviceId = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into sys.iam_device (id, device_no, name, device_kind, mode, owner_org_id, status) values (?, ?, ?, 'EX_PAD', 'SHARED', ?, 'ACTIVE')",
                deviceId,
                "TERM-" + deviceId.toString().substring(0, 8),
                "WP-1.18 maintenance acceptance terminal",
                orgId);
        String fingerprint =
                UUID.randomUUID().toString().replace("-", "")
                        + UUID.randomUUID().toString().replace("-", "");
        var now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.iam_device_cert (device_id, serial_no, fingerprint, subject, not_before, not_after, status) values (?, ?, ?, ?, ?, ?, 'VALID')",
                deviceId,
                "serial-" + deviceId,
                fingerprint,
                "CN=WP-1.18-maintenance-test",
                now.minusDays(1),
                now.plusDays(1));
        return fingerprint;
    }
}
