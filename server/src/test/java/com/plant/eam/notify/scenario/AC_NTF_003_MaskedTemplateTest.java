package com.plant.eam.notify.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.common.api.BizException;
import com.plant.eam.notify.api.NotifyRuleCommand;
import com.plant.eam.notify.api.NotifyTemplateCommand;
import com.plant.eam.notify.support.NotifyScenarioConfiguration;
import com.plant.eam.notify.support.NotifyScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.List;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.Import;

@DemoIntegrationTest
@Import(NotifyScenarioConfiguration.class)
class AC_NTF_003_MaskedTemplateTest extends NotifyScenarioSupport {
    @Test
    @DisplayName("AC-NTF-003 钉钉规则绑定引用 BUSINESS 变量的脱敏模板时拒绝保存")
    void maskedTemplateRejectsBusinessVariable() throws Exception {
        DemoUsers users = createDemoUsers();
        notifyAdminApi.saveTemplate(
                new NotifyTemplateCommand(
                        "ntf-003",
                        "通知 {{docNumber}}",
                        "设备 {{equipmentName}}",
                        "设备 {{equipmentName}}"));
        BizException error =
                captureBizException(
                        () ->
                                notifyAdminApi.saveRule(
                                        new NotifyRuleCommand(
                                                null,
                                                "urgent test",
                                                "test.notify.urgent",
                                                null,
                                                objectMapper.valueToTree(
                                                        List.of(
                                                                java.util.Map.of(
                                                                        "type",
                                                                        "USERS",
                                                                        "userIds",
                                                                        List.of(
                                                                                users.authorUserId()
                                                                                        .toString())))),
                                                List.of("DINGTALK"),
                                                null,
                                                "ONCE",
                                                null,
                                                null,
                                                true,
                                                true,
                                                "ntf-003",
                                                null,
                                                true)));
        assertThat(error.code()).isEqualTo("NTF-422");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.ntf_template where code = 'ntf-003'",
                                Integer.class))
                .isEqualTo(1);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.ntf_rule where event_code = 'test.notify.urgent'",
                                Integer.class))
                .isZero();
    }
}
