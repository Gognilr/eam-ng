package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.attr.api.AttrTemplateApi;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-013 Q-567适用配置存在性；非登记PUT/目标授权验收")
class AC_ASSET_013_SpecialRegistrationBindingMetadataTest extends PostgresTestSupport {
    @Autowired AttrTemplateApi templates;
    @Autowired JdbcTemplate jdbc;

    void binding(String kind, String ref, boolean enabled) {
        jdbc.update(
                "insert into sys.attr_template(code,name,target_kind,target_ref,enabled) values(?,'登记元数据测试',?,?,?)",
                UUID.randomUUID().toString(),
                kind,
                ref,
                enabled);
    }

    @Test
    @DisplayName("AC-ASSET-013 通用未发布配置必须识别为有绑定，不能误判无模板")
    void detectsGenericUnpublishedBinding() {
        binding("SE_REG", null, true);
        assertThat(templates.hasApplicableBinding("SE_REG", "TEST-KIND")).isTrue();
        assertThat(templates.templateFor("SE_REG", "TEST-KIND")).isEmpty();
        assertThat(templates.hasExactBinding("SE_REG", "TEST-KIND")).isFalse();
    }

    @Test
    @DisplayName("AC-ASSET-013 停用精确配置仍有绑定，不能当作无配置放行")
    void detectsDisabledExactBinding() {
        binding("SE_REG", "TEST-KIND", false);
        assertThat(templates.hasApplicableBinding("SE_REG", "TEST-KIND")).isTrue();
        assertThat(templates.templateFor("SE_REG", "TEST-KIND")).isEmpty();
        assertThat(templates.hasExactBinding("SE_REG", "TEST-KIND")).isTrue();
    }

    @Test
    @DisplayName("AC-ASSET-013 停用通用配置和空目标也能识别，原精确API空目标语义保留")
    void detectsDisabledGenericForEmptyTarget() {
        binding("SE_REG", null, false);
        assertThat(templates.hasApplicableBinding("SE_REG", null)).isTrue();
        assertThat(templates.hasApplicableBinding("SE_REG", "")).isTrue();
        assertThat(templates.hasApplicableBinding("SE_REG", "  ")).isTrue();
        assertThat(templates.hasExactBinding("SE_REG", null)).isFalse();
    }

    @Test
    @DisplayName("AC-ASSET-013 完全无绑定为false，不制造默认登记模板")
    void reportsNoBinding() {
        assertThat(templates.hasApplicableBinding("SE_REG", "TEST-KIND")).isFalse();
        assertThat(templates.hasApplicableBinding("SE_REG", null)).isFalse();
    }

    @Test
    @DisplayName("AC-ASSET-013 其他种类或目标绑定不应污染当前登记种类")
    void isolatesOtherTargetsAndKinds() {
        binding("SE_REG", "OTHER-KIND", true);
        binding("DOC_EXT", "TEST-KIND", true);
        assertThat(templates.hasApplicableBinding("SE_REG", "TEST-KIND")).isFalse();
        assertThat(templates.hasApplicableBinding("SE_REG", null)).isFalse();
    }
}
