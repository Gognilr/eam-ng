package com.plant.eam.notify.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.integration.api.IntegrationConfigCommand;
import com.plant.eam.integration.app.IntegrationConfigurationService;
import com.plant.eam.integration.app.IntegrationOutboxService;
import com.plant.eam.notify.api.NotifyTemplateCommand;
import com.plant.eam.notify.app.DingTalkDeliveryService;
import com.plant.eam.notify.spi.DingTalkGateway;
import com.plant.eam.notify.support.NotifyScenarioConfiguration;
import com.plant.eam.notify.support.NotifyScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@DemoIntegrationTest
@Import(NotifyScenarioConfiguration.class)
class AC_NTF_007_DingTalkDeliveryTest extends NotifyScenarioSupport {
    @MockitoBean private DingTalkGateway gateway;
    @Autowired private IntegrationOutboxService outbox;
    @Autowired private IntegrationConfigurationService integrations;
    @Autowired private DingTalkDeliveryService dingtalk;
    private final java.util.Set<UUID> fixtureRecipients = new java.util.HashSet<>();

    @org.junit.jupiter.api.AfterEach
    void disableExternalIntegrationFixture() {
        jdbcTemplate.update("update sys.itg_config set enabled = false where code = 'DINGTALK'");
        jdbcTemplate.update(
                "update sys.ntf_rule set enabled = false where event_code like 'test.notify.%'");
        for (UUID recipient : fixtureRecipients) {
            jdbcTemplate.update(
                    "update sys.ntf_delivery set status = 'SKIPPED' where status in ('PENDING','DEFERRED') and message_id in (select id from sys.ntf_message where recipient_id = ?)",
                    recipient);
            jdbcTemplate.update(
                    "update sys.itg_outbox set status = 'ABANDONED' where integration_code = 'DINGTALK' and business_key in (select id::text from sys.ntf_dingtalk_task where recipient_id = ? union all select 'poll:' || id::text from sys.ntf_dingtalk_task where recipient_id = ?)",
                    recipient,
                    recipient);
            jdbcTemplate.update(
                    "update sys.ntf_dingtalk_task set state = 'UNKNOWN' where recipient_id = ? and state in ('READY','REQUESTING','ACCEPTED')",
                    recipient);
        }
    }

    @Test
    @DisplayName("AC-NTF-007 每日汇总只发送一次，各消息保留独立送达记录")
    void digestUsesOnlyMaskedSnapshots() throws Exception {
        UUID recipient = prepare("ntf-007-digest", true);
        jdbcTemplate.update(
                "update sys.ntf_rule set enabled = false where event_code in ('test.notify.urgent', 'test.notify.due')");
        notifyAdminApi.saveTemplate(
                new NotifyTemplateCommand(
                        "ntf-007-digest-safe",
                        "设备 {{equipmentName}}",
                        "通知 {{docNumber}}",
                        "您有 {{count}} 条提醒"));
        saveRule(
                "test.notify.due",
                recipient,
                "ntf-007-digest-safe",
                List.of("DINGTALK"),
                "DAILY_DIGEST",
                null,
                false,
                true,
                null,
                null);
        for (int index = 0; index < 2; index++)
            publish(
                    "test.notify.due",
                    Map.of(
                            "dueDate",
                            java.time.LocalDate.of(2026, 9, 30),
                            "docNumber",
                            "synthetic-number-" + index,
                            "equipmentName",
                            "synthetic-equipment",
                            "count",
                            index + 1),
                    UUID.randomUUID());
        jdbcTemplate.update(
                "update sys.ntf_delivery set scheduled_at = ? where channel = 'DINGTALK' and message_id in (select id from sys.ntf_message where event_code = 'test.notify.due' and recipient_id = ?)",
                java.time.OffsetDateTime.now(clock),
                recipient);
        when(gateway.send(any(), anyLong(), anyString(), anyString(), any()))
                .thenReturn(objectMapper.readTree("{\"errcode\":0,\"task_id\":999}"));
        notifyService.dispatchDigest();
        UUID task = taskOf(recipient);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.ntf_delivery where dingtalk_task_id = ?",
                                Integer.class,
                                task))
                .isEqualTo(2);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select masked_text from sys.ntf_dingtalk_task where id = ?",
                                String.class,
                                task))
                .isEqualTo("您有 1 条提醒\n您有 2 条提醒");
        outbox.deliverPending();
        verify(gateway, times(1))
                .send(any(), anyLong(), anyString(), eq("您有 1 条提醒\n您有 2 条提醒"), any());
    }

    @Test
    @DisplayName("AC-NTF-007 未绑定账号跳过外部渠道，认证未完成可安全重试")
    void missingMappingAndAuthenticationFailure() throws Exception {
        UUID recipient = prepare("ntf-007-unbound", true);
        jdbcTemplate.update(
                "update sys.iam_user set dingtalk_user_id = null where id = ?", recipient);
        notifyService.dispatchDue();
        outbox.deliverPending();
        assertThat(deliveryStatus(taskOf(recipient))).isEqualTo("SKIPPED");
        verifyNoInteractions(gateway);
        UUID retryRecipient = prepare("ntf-007-auth", true);
        when(gateway.send(any(), anyLong(), anyString(), anyString(), any()))
                .thenThrow(new com.plant.eam.notify.domain.DingTalkBeforeSendException())
                .thenReturn(objectMapper.readTree("{\"errcode\":0,\"task_id\":111}"));
        notifyService.dispatchDue();
        UUID task = taskOf(retryRecipient);
        outbox.deliverPending();
        assertThat(taskState(task)).isEqualTo("READY");
        jdbcTemplate.update(
                "update sys.itg_outbox set next_attempt_at = ? where id = (select send_outbox_id from sys.ntf_dingtalk_task where id = ?)",
                java.time.OffsetDateTime.now(clock),
                task);
        outbox.deliverPending();
        assertThat(taskState(task)).isEqualTo("ACCEPTED");
        assertThat(deliveryStatus(task)).isEqualTo("PENDING");
    }

    @Test
    @DisplayName("AC-NTF-007 篡改载荷不得出站，查询超时不虚报发送成功")
    void alteredPayloadAndExpiredResultAreBlocked() throws Exception {
        UUID recipient = prepare("ntf-007-altered", true);
        notifyService.dispatchDue();
        UUID task = taskOf(recipient);
        jdbcTemplate.update(
                "update sys.itg_outbox set payload = '{\"maskedText\":\"synthetic-business-secret\"}'::jsonb where id = (select send_outbox_id from sys.ntf_dingtalk_task where id = ?)",
                task);
        outbox.deliverPending();
        verifyNoInteractions(gateway);
        assertThat(deliveryStatus(task)).isEqualTo("PENDING");
        UUID expiryRecipient = prepare("ntf-007-expired", true);
        when(gateway.send(any(), anyLong(), anyString(), anyString(), any()))
                .thenReturn(objectMapper.readTree("{\"errcode\":0,\"task_id\":222}"));
        notifyService.dispatchDue();
        UUID expired = taskOf(expiryRecipient);
        outbox.deliverPending();
        jdbcTemplate.update(
                "update sys.ntf_dingtalk_task set accepted_at = ?, next_poll_at = ? where id = ?",
                java.time.OffsetDateTime.now(clock).minusHours(2),
                java.time.OffsetDateTime.now(clock),
                expired);
        dingtalk.enqueuePolls();
        assertThat(taskState(expired)).isEqualTo("UNKNOWN");
        assertThat(deliveryStatus(expired)).isEqualTo("PENDING");
        verify(gateway, never()).progress(any(), anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("AC-NTF-007 脱敏出站、受理不虚报、按发送映射快照确认并防止重发")
    void confirmsOnlyExplicitRecipientResult() throws Exception {
        UUID recipient = prepare("ntf-007-success", true);
        when(gateway.send(
                        any(), eq(123L), eq("synthetic-target"), eq("您有紧急提醒"), any(Duration.class)))
                .thenReturn(objectMapper.readTree("{\"errcode\":0,\"task_id\":456}"));
        when(gateway.progress(any(), eq(123L), eq(456L), any(Duration.class)))
                .thenReturn(
                        objectMapper.readTree("{\"errcode\":0,\"progress\":{\"status\":1}}"),
                        objectMapper.readTree("{\"errcode\":0,\"progress\":{\"status\":2}}"));
        when(gateway.result(any(), eq(123L), eq(456L), any(Duration.class)))
                .thenReturn(
                        objectMapper.readTree(
                                "{\"errcode\":0,\"send_result\":{\"unread_user_id_list\":[\"synthetic-target\"]}}"));
        notifyService.dispatchDue();
        UUID task = taskOf(recipient);
        String payload =
                jdbcTemplate.queryForObject(
                        "select payload::text from sys.itg_outbox where id = (select send_outbox_id from sys.ntf_dingtalk_task where id = ?)",
                        String.class,
                        task);
        assertThat(payload)
                .contains("您有紧急提醒")
                .doesNotContain(
                        "equipmentName",
                        "synthetic-equipment",
                        "synthetic-target",
                        "docId",
                        "synthetic-number",
                        "appSecret");
        outbox.deliverPending();
        assertThat(deliveryStatus(task)).isEqualTo("PENDING");
        assertThat(taskState(task)).isEqualTo("ACCEPTED");
        // 模拟外部 task_id 已保存、发件箱成功状态尚未提交时的恢复重试。
        jdbcTemplate.update(
                "update sys.itg_outbox set status = 'FAILED', next_attempt_at = ? where id = (select send_outbox_id from sys.ntf_dingtalk_task where id = ?)",
                java.time.OffsetDateTime.now(clock),
                task);
        outbox.deliverPending();
        verify(gateway, times(1)).send(any(), anyLong(), anyString(), anyString(), any());
        jdbcTemplate.update(
                "update sys.iam_user set dingtalk_user_id = 'synthetic-new-target' where id = ?",
                recipient);
        pollNow(task);
        assertThat(deliveryStatus(task)).isEqualTo("PENDING");
        verify(gateway, never()).result(any(), anyLong(), anyLong(), any());
        pollNow(task);
        assertThat(deliveryStatus(task)).isEqualTo("SENT");
        assertThat(taskState(task)).isEqualTo("SUCCEEDED");
        notifyService.dispatchDue();
        outbox.deliverPending();
        verify(gateway, times(1)).send(any(), anyLong(), anyString(), anyString(), any());
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.itg_log where outbox_id in (select id from sys.itg_outbox where integration_code = 'DINGTALK') and (request_summary::text like '%synthetic-target%' or response_summary::text like '%synthetic-target%')",
                                Integer.class))
                .isZero();
    }

    @Test
    @DisplayName("AC-NTF-007 目标失败名单回写 FAILED，未知结果和发送超时不重发")
    void failuresAndUnknownResultsStayTruthful() throws Exception {
        UUID recipient = prepare("ntf-007-failure", true);
        when(gateway.send(any(), anyLong(), anyString(), anyString(), any()))
                .thenReturn(objectMapper.readTree("{\"errcode\":0,\"task_id\":789}"));
        when(gateway.progress(any(), anyLong(), anyLong(), any()))
                .thenReturn(objectMapper.readTree("{\"errcode\":0,\"progress\":{\"status\":2}}"));
        when(gateway.result(any(), anyLong(), anyLong(), any()))
                .thenReturn(
                        objectMapper.readTree(
                                "{\"errcode\":0,\"send_result\":{\"failed_user_id_list\":[\"synthetic-target\"]}}"));
        notifyService.dispatchDue();
        UUID task = taskOf(recipient);
        outbox.deliverPending();
        pollNow(task);
        assertThat(deliveryStatus(task)).isEqualTo("FAILED");

        reset(gateway);
        UUID timedRecipient = prepare("ntf-007-timeout", true);
        when(gateway.send(any(), anyLong(), anyString(), anyString(), any()))
                .thenThrow(new IllegalStateException("synthetic-sensitive-error"));
        notifyService.dispatchDue();
        UUID timedTask = taskOf(timedRecipient);
        outbox.deliverPending();
        notifyService.dispatchDue();
        outbox.deliverPending();
        assertThat(taskState(timedTask)).isEqualTo("UNKNOWN");
        assertThat(deliveryStatus(timedTask)).isEqualTo("PENDING");
        verify(gateway, times(1)).send(any(), anyLong(), anyString(), anyString(), any());
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select error from sys.ntf_dingtalk_task where id = ?",
                                String.class,
                                timedTask))
                .doesNotContain("synthetic-sensitive-error");
    }

    @Test
    @DisplayName("AC-NTF-007 集成关闭或账号未绑定时不调用外部渠道")
    void disabledIntegrationDoesNotSend() throws Exception {
        UUID recipient = prepare("ntf-007-disabled", false);
        notifyService.dispatchDue();
        outbox.deliverPending();
        assertThat(deliveryStatus(taskOf(recipient))).isEqualTo("PENDING");
        verifyNoInteractions(gateway);
    }

    private UUID prepare(String template, boolean enabled) throws Exception {
        return prepare(template, enabled, true);
    }

    private UUID prepare(String template, boolean enabled, boolean publishInitial)
            throws Exception {
        var users = createDemoUsers();
        fixtureRecipients.add(users.authorUserId());
        jdbcTemplate.update(
                "update sys.ntf_rule set enabled = false where event_code = 'test.notify.urgent'");
        var config =
                integrations.list().stream()
                        .filter(item -> item.code().equals("DINGTALK"))
                        .findFirst()
                        .orElseThrow();
        integrations.update(
                "DINGTALK",
                new IntegrationConfigCommand(
                        enabled,
                        null,
                        objectMapper.readTree("{\"agentId\":123}"),
                        objectMapper.readTree(
                                "{\"appKey\":\"synthetic-app\",\"appSecret\":\"synthetic-secret\"}"),
                        config.version()),
                users.authorUserId());
        jdbcTemplate.update(
                "update sys.iam_user set dingtalk_user_id = 'synthetic-target' where id = ?",
                users.authorUserId());
        notifyAdminApi.saveTemplate(
                new NotifyTemplateCommand(
                        template, "通知 {{docNumber}}", "设备 {{equipmentName}}", "您有紧急提醒"));
        saveRule(
                "test.notify.urgent",
                users.authorUserId(),
                template,
                List.of("DINGTALK"),
                "ONCE",
                null,
                true,
                true,
                null,
                null);
        if (publishInitial)
            publish(
                    "test.notify.urgent",
                    Map.of("docNumber", "synthetic-number", "equipmentName", "synthetic-equipment"),
                    UUID.randomUUID());
        return users.authorUserId();
    }

    @Test
    @DisplayName("AC-NTF-007 业务完成后尚未发送的钉钉任务不再调用外部渠道")
    void handledTodoDoesNotSendQueuedTask() throws Exception {
        UUID recipient = prepare("ntf-007-cancel", true, false);
        notifyAdminApi.saveTemplate(
                new NotifyTemplateCommand("ntf-007-todo", "您有待办", "请处理待办", "您有待办"));
        saveRule(
                "test.notify.todo",
                recipient,
                "ntf-007-todo",
                List.of("DINGTALK"),
                "ONCE",
                null,
                false,
                false,
                null,
                null);
        UUID document = UUID.randomUUID();
        publish("test.notify.todo", Map.of("docNumber", "synthetic-todo"), document);
        notifyService.dispatchDue();
        UUID task = taskOf(recipient);
        publish("test.notify.todo.completed", Map.of("docNumber", "synthetic-todo"), document);
        outbox.deliverPending();
        assertThat(deliveryStatus(task)).isEqualTo("SKIPPED");
        verifyNoInteractions(gateway);
    }

    private UUID taskOf(UUID recipient) {
        return jdbcTemplate.queryForObject(
                "select id from sys.ntf_dingtalk_task where recipient_id = ? order by created_at desc limit 1",
                UUID.class,
                recipient);
    }

    private String taskState(UUID task) {
        return jdbcTemplate.queryForObject(
                "select state from sys.ntf_dingtalk_task where id = ?", String.class, task);
    }

    private String deliveryStatus(UUID task) {
        return jdbcTemplate.queryForObject(
                "select status from sys.ntf_delivery where dingtalk_task_id = ? limit 1",
                String.class,
                task);
    }

    private void pollNow(UUID task) {
        jdbcTemplate.update(
                "update sys.ntf_dingtalk_task set next_poll_at = ? where id = ?",
                java.time.OffsetDateTime.now(clock),
                task);
        dingtalk.enqueuePolls();
        outbox.deliverPending();
    }
}
