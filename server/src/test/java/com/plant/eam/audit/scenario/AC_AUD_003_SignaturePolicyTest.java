package com.plant.eam.audit.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.audit.spi.SignatureIdentityPort;
import com.plant.eam.config.spi.*;
import com.plant.eam.support.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
class AC_AUD_003_SignaturePolicyTest extends PostgresTestSupport {
    @Autowired List<ConfigContributor> contributors;
    @MockitoBean SignatureIdentityPort identity;

    @Test
    @DisplayName("AC-AUD-003 签名策略通用及单据作用域自然键支持配置导入、导出和差异")
    void policiesRoundTripWithoutDeletingDefaults() {
        var audit =
                contributors.stream()
                        .filter(c -> c.section().equals("audit"))
                        .findFirst()
                        .orElseThrow();
        when(identity.current())
                .thenReturn(new SignatureIdentityPort.Actor(UUID.randomUUID(), null, "测试操作者"));
        int baseline = audit.export(new ExportScope(Set.of())).size();
        var incoming =
                new ConfigItem(
                        "APPROVE_SIGNED@AUD_TEST",
                        "测试策略",
                        Map.of(
                                "purpose",
                                "APPROVE_SIGNED",
                                "docType",
                                "AUD_TEST",
                                "level",
                                "REAUTH_INK",
                                "allowSample",
                                false,
                                "statement",
                                "确认测试内容"),
                        null);
        assertThat(audit.diff(List.of(incoming)).entries())
                .extracting(ConfigDiffEntry::changeType)
                .containsExactly(ConfigChangeType.NEW);
        audit.apply(List.of(incoming), ConfigApplyMode.ADD_AND_UPDATE);
        assertThat(audit.export(new ExportScope(Set.of()))).hasSize(baseline + 1);
        assertThat(audit.diff(List.of(incoming)).entries())
                .extracting(ConfigDiffEntry::changeType)
                .containsExactly(ConfigChangeType.SAME);
        var exported = audit.export(new ExportScope(Set.of(incoming.code())));
        assertThat(exported).hasSize(1);
        audit.apply(exported, ConfigApplyMode.ADD_AND_UPDATE);
        assertThat(audit.export(new ExportScope(Set.of()))).hasSize(baseline + 1);
        assertThatThrownBy(
                        () ->
                                audit.diff(
                                        List.of(
                                                new ConfigItem(
                                                        "BAD",
                                                        "测试策略",
                                                        Map.of(
                                                                "level",
                                                                "FIELD_INK",
                                                                "allowSample",
                                                                true),
                                                        null))))
                .isInstanceOf(ConfigPackageInvalidException.class);
    }
}
