package com.plant.eam.config.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.util.*;
import org.junit.jupiter.api.*;

@DemoIntegrationTest
@DisplayName("AC-CFG-004 新厂配置预览仅限本人，不能覆盖已有值")
class AC_CFG_004_AssetDefaultsTest extends DemoScenarioSupport {
    @Test
    void previewOnly() throws Exception {
        var users = createDemoUsers();
        // 仅隔离测试用户，使用真实权限解析与私有包文件。
        var role =
                jdbcTemplate.queryForObject(
                        """
                select r.role_id from sys.auth_post_role r
                join sys.org_person_post a on a.post_id=r.post_id
                where a.person_id=(select person_id from sys.iam_user where id=?) limit 1
                """,
                        UUID.class,
                        users.authorUserId());
        jdbcTemplate.update(
                """
                insert into sys.auth_role_permission(role_id,permission_code)
                values (?,'sys:package:import') on conflict do nothing
                """,
                role);
        var session = login(users.authorUsername(), users.authorPassword());
        String url = "/api/v1/config/packages/";
        var before =
                jdbcTemplate.queryForList(
                        "select code,version,enabled from asset.asset_domain order by code");
        var result =
                mockMvc.perform(post(url + "asset-defaults/preview").session(session).with(csrf()))
                        .andExpect(status().isOk())
                        .andReturn();
        var body = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(body.path("sourceEnv").asString()).isEqualTo("ASSET_SEED");
        assertThat(body.path("counts").path("asset-domains").asInt()).isPositive();
        assertThat(body.path("counts").path("approval").asInt()).isPositive();
        assertThat(
                        jdbcTemplate.queryForList(
                                "select code,version,enabled from asset.asset_domain order by code"))
                .isEqualTo(before);
        var change =
                body.path("diff")
                        .valueStream()
                        .filter(d -> !"NEW".equals(d.path("changeType").asString()))
                        .findFirst()
                        .orElseThrow();
        var request =
                Map.of(
                        "selectedItems",
                        Map.of(
                                change.path("section").asString(),
                                List.of(change.path("code").asString())));
        mockMvc.perform(
                        post(url + body.path("id").asString() + "/actions/apply")
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().is4xxClientError());
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select status from sys.cfg_package_log where id=?::uuid",
                                String.class,
                                body.path("id").asString()))
                .isEqualTo("PREVIEWED");
    }
}
