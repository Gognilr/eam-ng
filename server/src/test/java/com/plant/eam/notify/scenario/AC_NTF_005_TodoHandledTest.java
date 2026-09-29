package com.plant.eam.notify.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.notify.support.NotifyScenarioConfiguration;
import com.plant.eam.notify.support.NotifyScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.Import;

@DemoIntegrationTest
@Import(NotifyScenarioConfiguration.class)
class AC_NTF_005_TodoHandledTest extends NotifyScenarioSupport {
    @Test
    @DisplayName("AC-NTF-005 待办完成事件标记消息已处理并停止重复发送")
    void completionMarksRelatedTodoHandledAndStopsRepeat() throws Exception {
        DemoUsers users = createDemoUsers();
        saveTemplate("ntf-005");
        saveRule(
                "test.notify.todo",
                users.authorUserId(),
                "ntf-005",
                List.of("BROWSER"),
                "REPEAT",
                15,
                false,
                false,
                null,
                null);
        UUID doc = UUID.randomUUID();
        publish("test.notify.todo", Map.of("docNumber", "TODO-NTF-005"), doc);
        UUID message = latestMessage("test.notify.todo", users.authorUserId());

        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.scheduled_tasks where task_name = 'notify.repeat' and task_instance = ?",
                                Integer.class,
                                message.toString()))
                .isPositive();
        publish("test.notify.todo.completed", Map.of("docNumber", "TODO-NTF-005"), doc);

        assertThat(
                        jdbcTemplate.queryForObject(
                                "select handled_at from sys.ntf_message where id = ?",
                                java.time.OffsetDateTime.class,
                                message))
                .isNotNull();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.scheduled_tasks where task_name = 'notify.repeat' and task_instance = ?",
                                Integer.class,
                                message.toString()))
                .isZero();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.ntf_delivery where message_id = ? and status in ('PENDING', 'DEFERRED')",
                                Integer.class,
                                message))
                .isZero();
    }
}
