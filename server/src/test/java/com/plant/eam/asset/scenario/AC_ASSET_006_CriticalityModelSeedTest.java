package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.config.api.ParamApi;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-006 关键性模型内置参数及默认配置包")
class AC_ASSET_006_CriticalityModelSeedTest extends PostgresTestSupport {
    private static final String CODE = "asset.criticality.model";

    @Autowired JdbcTemplate jdbc;
    @Autowired ParamApi parameters;

    @Autowired
    @Qualifier("defaultParameterSeedRunner")
    ApplicationRunner seed;

    @Test
    @DisplayName("AC-ASSET-006 空库迁移与默认包原文一致，重复登记和初始化都保留定制值")
    void registersModelAndPreservesOverride() throws Exception {
        var rows = jdbc.queryForList("select * from sys.cfg_param where code = ?", CODE);
        assertThat(rows).hasSize(1);
        var row = rows.getFirst();
        assertThat(row)
                .containsEntry("module_code", "asset")
                .containsEntry("value_type", "JSON")
                .containsEntry("editable", true);
        String model = (String) row.get("default_value");
        assertThat(model)
                .isNotBlank()
                .isEqualTo(row.get("value"))
                .isEqualTo(parameters.requiredValue(CODE));

        jdbc.update("update sys.cfg_param set value = null where code = ?", CODE);
        assertThat(parameters.requiredValue(CODE)).isEqualTo(model);
        String custom = model.replace("3.5", "3.50000000000000000001");
        assertThat(custom).isNotEqualTo(model);
        jdbc.update(
                "update sys.cfg_param set value = ?, version = version + 1 where code = ?",
                custom,
                CODE);
        var before = jdbc.queryForMap("select * from sys.cfg_param where code = ?", CODE);
        jdbc.execute(
                (ConnectionCallback<Void>)
                        connection -> {
                            ScriptUtils.executeSqlScript(
                                    connection,
                                    new ClassPathResource(
                                            "db/migration/asset/V202612270907__asset_criticality_model.sql"));
                            return null;
                        });
        seed.run(new DefaultApplicationArguments());
        assertThat(jdbc.queryForMap("select * from sys.cfg_param where code = ?", CODE))
                .isEqualTo(before);
        assertThat(parameters.requiredValue(CODE)).isEqualTo(custom);
    }
}
