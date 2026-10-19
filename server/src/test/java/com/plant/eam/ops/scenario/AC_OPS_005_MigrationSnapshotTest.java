package com.plant.eam.ops.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.time.format.DateTimeFormatter;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.info.BuildProperties;

@DemoIntegrationTest
class AC_OPS_005_MigrationSnapshotTest extends DemoScenarioSupport {

    @Autowired private BuildProperties buildProperties;

    @Test
    @DisplayName("AC-OPS-005 迁移快照受权限保护且与 public Flyway 历史及运行构建元数据一致")
    void migrationSnapshotReportsValidatedAppliedHistoryAndBuildIdentity() throws Exception {
        var users = createDemoUsers();
        grantUserPermission(users.authorUserId(), "ops:health:view");
        grantUserPermission(users.approverUserId(), "ops:migration:view");
        var healthOnly = login(users.authorUsername(), users.authorPassword());
        var migrationReader = login(users.approverUsername(), users.approverPassword());

        mockMvc.perform(get("/api/v1/ops/migrations")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/ops/migrations").session(healthOnly))
                .andExpect(status().isForbidden());

        var response =
                mockMvc.perform(get("/api/v1/ops/migrations").session(migrationReader))
                        .andExpect(status().isOk())
                        .andReturn();
        var snapshot = objectMapper.readTree(response.getResponse().getContentAsString());
        assertThat(snapshot.path("artifactVersion").asText())
                .isEqualTo(buildProperties.getVersion());
        assertThat(snapshot.path("buildId").asText())
                .isEqualTo(DateTimeFormatter.ISO_INSTANT.format(buildProperties.getTime()));
        assertThat(snapshot.path("validationSuccessful").asBoolean()).isTrue();

        assertThat(
                        jdbcTemplate.queryForObject(
                                "select to_regclass('public.flyway_schema_history') is not null",
                                Boolean.class))
                .isTrue();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select to_regclass('sys.flyway_schema_history') is null",
                                Boolean.class))
                .isTrue();
        int historyCount =
                jdbcTemplate.queryForObject(
                        "select count(*) from public.flyway_schema_history where success",
                        Integer.class);
        var migrations = snapshot.path("migrations");
        assertThat(migrations).hasSize(historyCount);
        var maintenanceMigration =
                StreamSupport.stream(migrations.spliterator(), false)
                        .filter(row -> row.path("version").asText().equals("202610021100"))
                        .findFirst()
                        .orElseThrow();
        assertThat(maintenanceMigration.path("script").asText())
                .contains("ops_maintenance_notices");
        assertThat(maintenanceMigration.path("checksum").isNumber()).isTrue();
        assertThat(maintenanceMigration.path("success").asBoolean()).isTrue();
        assertThat(response.getResponse().getContentAsString())
                .doesNotContain("jdbc:", "password", "C:\\");
    }
}
