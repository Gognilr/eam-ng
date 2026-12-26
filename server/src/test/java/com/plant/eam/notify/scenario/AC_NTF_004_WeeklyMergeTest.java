package com.plant.eam.notify.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.notify.support.NotifyScenarioConfiguration;
import com.plant.eam.notify.support.NotifyScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.Import;

@DemoIntegrationTest
@Import(NotifyScenarioConfiguration.class)
class AC_NTF_004_WeeklyMergeTest extends NotifyScenarioSupport {
    @Test
    @DisplayName("AC-NTF-004 同一 ISO 周的到期提醒合并并保留全部单据引用")
    void eventsInSameIsoWeekMergeAndKeepDocumentReferences() throws Exception {
        DemoUsers users = createDemoUsers();
        saveTemplate("ntf-004");
        saveRule(
                "test.notify.due",
                users.authorUserId(),
                "ntf-004",
                List.of("BROWSER"),
                "ONCE",
                null,
                false,
                false,
                "event.code + week",
                null);
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        publish(
                "test.notify.due",
                Map.of(
                        "dueDate",
                        LocalDate.of(2026, 9, 29),
                        "docNumber",
                        "WO-NTF-004-A",
                        "equipmentName",
                        "泵 P-100",
                        "count",
                        1),
                first);
        publish(
                "test.notify.due",
                Map.of(
                        "dueDate",
                        LocalDate.of(2026, 10, 2),
                        "docNumber",
                        "WO-NTF-004-B",
                        "equipmentName",
                        "泵 P-101",
                        "count",
                        1),
                second);

        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.ntf_message where recipient_id = ? and event_code = 'test.notify.due'",
                                Integer.class,
                                users.authorUserId()))
                .isEqualTo(1);
        UUID message = latestMessage("test.notify.due", users.authorUserId());
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select merged_count from sys.ntf_message where id = ?",
                                Integer.class,
                                message))
                .isEqualTo(2);
        assertThat(
                        jdbcTemplate.queryForList(
                                "select doc_id from sys.ntf_message_doc where message_id = ? order by doc_id",
                                UUID.class,
                                message))
                .containsExactlyInAnyOrder(first, second);
        var hidden =
                notifyApi.messages(users.authorUserId(), 1, 20, null, null).stream()
                        .filter(item -> item.id().equals(message))
                        .findFirst()
                        .orElseThrow();
        assertThat(hidden.title()).isEqualTo("业务通知");
        assertThat(hidden.body()).isEqualTo("相关内容当前不可查看");
        assertThat(hidden.documents()).isEmpty();
        assertThat(hidden.availableActions()).doesNotContain("open");
        assertThat(hidden.docId()).isNull();
        var context = org.springframework.security.core.context.SecurityContextHolder.getContext();
        UUID allowed;
        try {
            allowed = createRequest(users, login(users.authorUsername(), users.authorPassword()));
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.setContext(context);
        }
        jdbcTemplate.update(
                "insert into sys.ntf_message_doc(message_id,doc_type,doc_id) values (?,'DEMO_REQ',?)",
                message,
                allowed);
        var mixed =
                notifyApi.messages(users.authorUserId(), 1, 20, null, null).stream()
                        .filter(item -> item.id().equals(message))
                        .findFirst()
                        .orElseThrow();
        assertThat(mixed.documents()).extracting(item -> item.docId()).containsExactly(allowed);
        assertThat(mixed.title()).isEqualTo("业务通知");
        assertThat(mixed.availableActions()).contains("open");
        notifyApi.publish(
                new com.plant.eam.notify.api.NotifyCommand(
                        users.authorUserId(),
                        "test.notify.visible",
                        "ALERT",
                        "可读标题",
                        "可读正文",
                        "DEMO_REQ",
                        allowed));
        assertThat(notifyApi.messages(users.authorUserId(), 1, 20, null, null))
                .anyMatch(item -> "可读标题".equals(item.title()) && "可读正文".equals(item.body()));
        notifyApi.markRead(users.authorUserId(), message);
        assertThat(
                        notifyApi.messages(users.authorUserId(), 1, 20, null, null).stream()
                                .filter(item -> item.id().equals(message))
                                .findFirst()
                                .orElseThrow()
                                .readAt())
                .isNotNull();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select title from sys.ntf_message where id=?",
                                String.class,
                                message))
                .contains("WO-NTF-004");
        notifyApi.publish(
                new com.plant.eam.notify.api.NotifyCommand(
                        users.authorUserId(),
                        "test.notify.normal",
                        "ALERT",
                        "独立提醒",
                        "无关联内容",
                        null,
                        null));
        assertThat(notifyApi.messages(users.authorUserId(), 1, 20, null, null))
                .anyMatch(item -> "独立提醒".equals(item.title()) && "无关联内容".equals(item.body()));
    }
}
