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
    }
}
