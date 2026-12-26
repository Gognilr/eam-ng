package com.plant.eam.notify.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.notify.support.NotifyScenarioAppPushGateway;
import com.plant.eam.notify.support.NotifyScenarioConfiguration;
import com.plant.eam.notify.support.NotifyScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

@DemoIntegrationTest
@Import(NotifyScenarioConfiguration.class)
class AC_NTF_006_AppDeliveryTest extends NotifyScenarioSupport {

    @Autowired private NotifyScenarioAppPushGateway appPush;

    @Test
    @DisplayName("AC-NTF-006 App 消息离线或写入失败时保留待发送并在重连成功后补发")
    void appDeliveryRemainsPendingUntilAnOnlineSessionAcceptsTheMessage() throws Exception {
        DemoUsers users = createDemoUsers();
        saveTemplate("ntf-006");
        saveRule(
                "test.notify.todo",
                users.authorUserId(),
                "ntf-006",
                List.of("APP"),
                "ONCE",
                null,
                false,
                false,
                null,
                null);
        UUID documentId = UUID.randomUUID();
        publish("test.notify.todo", java.util.Map.of("docNumber", "TODO-NTF-006"), documentId);
        UUID messageId = latestMessage("test.notify.todo", users.authorUserId());

        notifyService.dispatchDue();
        assertPending(messageId);
        assertThat(appPush.sentEvents()).isEmpty();

        appPush.setOnlineUsers(Set.of(users.authorUserId()));
        appPush.setSendSucceeds(false);
        notifyService.replayApp(users.authorUserId());
        assertPending(messageId);
        assertThat(appPush.sentEvents()).isEmpty();

        appPush.setSendSucceeds(true);
        notifyService.replayApp(users.authorUserId());
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select status from sys.ntf_delivery where message_id = ? and channel = 'APP'",
                                String.class,
                                messageId))
                .isEqualTo("SENT");
        assertThat(appPush.sentEvents())
                .singleElement()
                .extracting(event -> event.type())
                .isEqualTo("notify.app");
        assertThat(appPush.sentEvents().getFirst().payload().toString())
                .doesNotContain("TODO-NTF-006", documentId.toString())
                .contains("业务通知");
    }

    private void assertPending(UUID messageId) {
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select status from sys.ntf_delivery where message_id = ? and channel = 'APP'",
                                String.class,
                                messageId))
                .isEqualTo("PENDING");
    }
}
