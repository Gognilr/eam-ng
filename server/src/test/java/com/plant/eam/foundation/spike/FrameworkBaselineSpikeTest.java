package com.plant.eam.foundation.spike;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.plant.eam.EamApplication;
import com.plant.eam.support.MockMvcTestConfiguration;
import com.plant.eam.support.NoTestUsersConfiguration;
import com.plant.eam.support.PostgresTestSupport;
import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.test.context.ActiveProfiles;

@Tag("spike")
@SpringBootTest
@ActiveProfiles("test")
@Import({NoTestUsersConfiguration.class, MockMvcTestConfiguration.class})
class FrameworkBaselineSpikeTest extends PostgresTestSupport {

    @Autowired private Flyway flyway;

    @Autowired private SqlSessionFactory sqlSessionFactory;

    @Test
    @DisplayName("spike-01 Boot、Modulith、MyBatis-Plus、Flyway 与 PostgreSQL 18 可同时启动")
    void frameworkBaselineStartsTogether() {
        assertThat(flyway.info().current()).isNotNull();
        assertThat(sqlSessionFactory.getConfiguration()).isInstanceOf(MybatisConfiguration.class);
    }

    @Test
    @DisplayName("spike-01 Spring Modulith 模块边界验证通过")
    void moduleBoundariesAreValid() {
        ApplicationModules.of(EamApplication.class).verify();
    }
}
