package com.plant.eam.config.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.FeatureFlagApi;
import com.plant.eam.config.app.ConfigManagementService;
import com.plant.eam.support.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-PM-014 预测开关版本与授权")
class AC_PM_014_ForecastSwitchTest extends PostgresTestSupport {
    @Autowired ConfigManagementService config;
    @Autowired FeatureFlagApi flags;
    @Autowired JdbcTemplate db;

    @Test
    void failClosedAndReadBack() {
        String code = "pm.condition-forecast";
        var original =
                config.featureFlags().stream()
                        .filter(f -> code.equals(f.code()))
                        .findFirst()
                        .orElseThrow();
        assertThat(original.enabled()).isFalse();
        assertThatThrownBy(() -> config.updateFeatureFlag(code, true, original.version()))
                .isInstanceOf(BizException.class);
        assertThat(flags.enabled(code)).isFalse();
        assertThatThrownBy(() -> config.updateFeatureFlag(code, true, original.version() + 1))
                .isInstanceOf(BizException.class);
        assertThat(
                        db.queryForObject(
                                "select version from sys.cfg_feature_flag where code=?",
                                Long.class,
                                code))
                .isEqualTo(original.version());
    }
}
