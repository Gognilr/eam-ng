package com.plant.eam.notify.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
class WorkbenchMessagePaginationTest extends DemoScenarioSupport {
    private static final String MESSAGES = "/api/v1/notify/messages";

    @Test
    @DisplayName("QA-05 同时创建的站内消息跨页标为已读后，工作台仍按原顺序展示本人的全部消息")
    void readDoesNotMoveTiedMessagesBetweenPages() throws Exception {
        DemoUsers users = createDemoUsers();
        MockHttpSession session = login(users.authorUsername(), users.authorPassword());

        OffsetDateTime createdAt = OffsetDateTime.now(clock);
        long batch = UUID.randomUUID().getMostSignificantBits();
        List<UUID> expected = new ArrayList<>();
        for (int i = 1; i <= 23; i++) {
            UUID id = new UUID(batch, i);
            insertMessage(id, users.authorUserId(), createdAt);
            expected.addFirst(id);
        }
        insertMessage(new UUID(batch, 24), users.approverUserId(), createdAt);

        List<UUID> actual = new ArrayList<>(page(session, 1, false, 23, 10));
        // 另一视图标记已读；未筛选的工作台不应因此改变结果集或顺序。
        mockMvc.perform(
                        post(MESSAGES + "/{id}/actions/read", expected.getFirst())
                                .session(session)
                                .with(csrf()))
                .andExpect(status().isNoContent());
        List<UUID> second = page(session, 2, false, 23, 10);
        actual.addAll(second);
        actual.addAll(page(session, 3, false, 23, 3));

        assertThat(actual).doesNotHaveDuplicates().containsExactlyElementsOf(expected);
        assertThat(page(session, 2, false, 23, 10)).isEqualTo(second);
        assertThat(page(session, 4, false, 23, 0)).isEmpty();
        assertThat(page(session, 1, true, 22, 10))
                .containsExactlyElementsOf(expected.subList(1, 11));
    }

    private void insertMessage(UUID id, UUID recipient, OffsetDateTime createdAt) {
        jdbcTemplate.update(
                "insert into sys.ntf_message (id, created_at, recipient_id, event_code, category, title) values (?, ?, ?, ?, ?, ?)",
                id,
                createdAt,
                recipient,
                "test.notify.pagination",
                "RESULT",
                "工作台翻页测试");
    }

    private List<UUID> page(
            MockHttpSession session, int number, boolean unreadOnly, int total, int count)
            throws Exception {
        var request =
                get(MESSAGES)
                        .session(session)
                        .param("page", Integer.toString(number))
                        .param("size", "10");
        if (unreadOnly) request.param("unread", "true");
        var result = mockMvc.perform(request).andExpect(status().isOk()).andReturn();
        JsonNode response = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(response.path("page").asInt()).isEqualTo(number);
        assertThat(response.path("size").asInt()).isEqualTo(10);
        assertThat(response.path("total").asInt()).isEqualTo(total);
        JsonNode items = response.path("items");
        assertThat(items.isArray()).isTrue();
        List<UUID> ids = new ArrayList<>();
        for (JsonNode item : items) ids.add(UUID.fromString(item.path("id").asString()));
        assertThat(ids).hasSize(count);
        return ids;
    }
}
