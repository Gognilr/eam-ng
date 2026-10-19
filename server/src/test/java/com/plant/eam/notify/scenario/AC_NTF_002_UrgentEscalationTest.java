package com.plant.eam.notify.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.notify.support.NotifyScenarioConfiguration;
import com.plant.eam.notify.support.NotifyScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.Import;

@DemoIntegrationTest
@Import(NotifyScenarioConfiguration.class)
class AC_NTF_002_UrgentEscalationTest extends NotifyScenarioSupport {
    @Test
    @DisplayName("AC-NTF-002 紧急消息持久化十分钟升级任务，确认后停止升级")
    void urgentAcknowledgementCancelsEscalationAndUnacknowledgedMessageEscalates()
            throws Exception {
        DemoUsers users = createDemoUsers();
        saveTemplate("ntf-002");
        saveRule(
                "test.notify.urgent",
                users.authorUserId(),
                "ntf-002",
                List.of("BROWSER"),
                "ONCE",
                null,
                true,
                true,
                null,
                "[{\"afterMinutes\":10,\"recipients\":[{\"type\":\"USERS\",\"userIds\":[\""
                        + users.approverUserId()
                        + "\"]}]}]");

        publish(
                "test.notify.urgent",
                Map.of("docNumber", "URG-ACK-001", "equipmentName", "泵 P-100"),
                UUID.randomUUID());
        UUID acknowledged = latestMessage("test.notify.urgent", users.authorUserId());
        OffsetDateTime runAt =
                jdbcTemplate.queryForObject(
                        "select execution_time from sys.scheduled_tasks where task_name = 'notify.escalation' and task_instance = ?",
                        OffsetDateTime.class,
                        acknowledged.toString());
        assertThat(runAt)
                .isEqualTo(OffsetDateTime.of(2026, 9, 29, 23, 10, 0, 0, ZoneOffset.ofHours(8)));

        notifyApi.acknowledge(users.authorUserId(), acknowledged);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select acked_at from sys.ntf_message where id = ?",
                                OffsetDateTime.class,
                                acknowledged))
                .isNotNull();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.scheduled_tasks where task_name = 'notify.escalation' and task_instance = ?",
                                Integer.class,
                                acknowledged.toString()))
                .isZero();

        publish(
                "test.notify.urgent",
                Map.of("docNumber", "URG-ACK-002", "equipmentName", "泵 P-100"),
                UUID.randomUUID());
        UUID unattended =
                jdbcTemplate.queryForObject(
                        "select id from sys.ntf_message where event_code = ? and recipient_id = ? and acked_at is null order by created_at desc, id desc limit 1",
                        UUID.class,
                        "test.notify.urgent",
                        users.authorUserId());
        escalationService.process(unattended, 0);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.ntf_message where recipient_id = ? and event_code = 'test.notify.urgent'",
                                Integer.class,
                                users.approverUserId()))
                .isEqualTo(1);
    }
}
