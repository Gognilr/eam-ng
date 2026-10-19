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
class AC_NTF_001_QuietHoursTest extends NotifyScenarioSupport {
    @Test
    @DisplayName("AC-NTF-001 夜间到期提醒并入次日八时汇总，紧急通知立即送达")
    void quietHoursDigestAndUrgentDelivery() throws Exception {
        DemoUsers users = createDemoUsers();
        saveTemplate("ntf-001");
        saveRule(
                "test.notify.due",
                users.authorUserId(),
                "ntf-001",
                List.of("BROWSER"),
                "DAILY_DIGEST",
                null,
                false,
                true,
                null,
                null);
        publish(
                "test.notify.due",
                Map.of(
                        "dueDate",
                        LocalDate.of(2026, 9, 30),
                        "docNumber",
                        "WO-NTF-001",
                        "equipmentName",
                        "泵 P-100",
                        "count",
                        1),
                UUID.randomUUID());

        UUID due = latestMessage("test.notify.due", users.authorUserId());
        OffsetDateTime scheduled =
                jdbcTemplate.queryForObject(
                        "select scheduled_at from sys.ntf_delivery where message_id = ? and channel = 'BROWSER'",
                        OffsetDateTime.class,
                        due);
        assertThat(scheduled)
                .isEqualTo(OffsetDateTime.of(2026, 9, 30, 8, 0, 0, 0, ZoneOffset.ofHours(8)));

        saveRule(
                "test.notify.urgent",
                users.authorUserId(),
                "ntf-001",
                List.of("BROWSER"),
                "ONCE",
                null,
                true,
                true,
                null,
                null);
        publish(
                "test.notify.urgent",
                Map.of("docNumber", "URG-NTF-001", "equipmentName", "泵 P-100"),
                UUID.randomUUID());
        UUID urgent = latestMessage("test.notify.urgent", users.authorUserId());
        OffsetDateTime urgentAt =
                jdbcTemplate.queryForObject(
                        "select scheduled_at from sys.ntf_delivery where message_id = ? and channel = 'BROWSER'",
                        OffsetDateTime.class,
                        urgent);
        assertThat(urgentAt)
                .isEqualTo(OffsetDateTime.of(2026, 9, 29, 23, 0, 0, 0, ZoneOffset.ofHours(8)));
    }
}
