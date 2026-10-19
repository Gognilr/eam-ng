package com.plant.eam.lifecycle.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleDictionaryTypeDef;
import com.plant.eam.common.module.ModuleDocTypeDef;
import com.plant.eam.common.module.ModuleExtensionDef;
import com.plant.eam.common.module.ModuleJobDef;
import com.plant.eam.common.module.ModuleMenuDef;
import com.plant.eam.common.module.ModuleNotifyEventDef;
import com.plant.eam.common.module.ModulePermissionDef;
import com.plant.eam.common.module.ModuleRuleSetTypeDef;
import com.plant.eam.common.module.ModuleSyncDatasetDef;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.lifecycle.api.TodoItem;
import com.plant.eam.lifecycle.spi.TodoProvider;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;

@DemoIntegrationTest
@Import(AC_LC_006_TodoAndDocTypeApiTest.Providers.class)
class AC_LC_006_TodoAndDocTypeApiTest extends DemoScenarioSupport {

    @Autowired
    @Qualifier("alphaTodoProvider")
    private CountingTodoProvider alphaProvider;

    @Test
    @DisplayName("AC-LC-006 待办提供者按编码聚合，单据类型目录同步并保留管理员配置")
    void todoProvidersAndDocumentTypeCatalogAreAggregated() throws Exception {
        DemoUsers users = createDemoUsers();
        grantConfigurationPermissions(users.authorUserId());
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());

        mockMvc.perform(get("/api/v1/lifecycle/todos").session(author).param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].title").value("alpha-item"));

        mockMvc.perform(get("/api/v1/lifecycle/todos").session(author).param("limit", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        mockMvc.perform(get("/api/v1/lifecycle/todos/count").session(author))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alpha").value(2))
                .andExpect(jsonPath("$.beta").value(3));
        mockMvc.perform(get("/api/v1/lifecycle/todos/count").session(author))
                .andExpect(status().isOk());
        assertThat(alphaProvider.countCalls()).isEqualTo(1);

        mockMvc.perform(get("/api/v1/lifecycle/doc-types").session(author))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$[?(@.code == 'LC_TEST_DOC')].attachmentCategoryCodes[0]")
                                .value("PHOTO"));

        mockMvc.perform(
                        put("/api/v1/lifecycle/doc-types/LC_TEST_DOC")
                                .session(author)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        """
                                                {"numberRuleCode":"LC_TEST_RULE_V2","extTemplateCode":"LC_TEST_ATTR"}
                                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.numberRuleCode").value("LC_TEST_RULE_V2"))
                .andExpect(jsonPath("$.extTemplateCode").value("LC_TEST_ATTR"));
    }

    private void grantConfigurationPermissions(UUID userId) {
        UUID roleId =
                jdbcTemplate.queryForObject(
                        """
                                select r.id
                                from sys.auth_role r
                                join sys.auth_post_role pr on pr.role_id = r.id
                                join sys.org_post p on p.id = pr.post_id
                                join sys.org_person_post pp on pp.post_id = p.id
                                join sys.iam_user u on u.person_id = pp.person_id
                                where u.id = ? and r.code like 'ROLE_A_%'
                                """,
                        UUID.class, userId);
        jdbcTemplate.update(
                "insert into sys.auth_role_permission (role_id, permission_code) values (?, 'sys:config:view'), (?, 'sys:config:edit')",
                roleId,
                roleId);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Providers {

        @Bean
        EamModule lifecycleScenarioDocTypeModule() {
            return new TestDocTypeModule();
        }

        @Bean
        CountingTodoProvider alphaTodoProvider() {
            return new CountingTodoProvider("alpha", "alpha-item", 2);
        }

        @Bean
        CountingTodoProvider betaTodoProvider() {
            return new CountingTodoProvider("beta", "beta-item", 3);
        }
    }

    static final class CountingTodoProvider implements TodoProvider {
        private final String code;
        private final String title;
        private final int count;
        private final AtomicInteger countCalls = new AtomicInteger();

        CountingTodoProvider(String code, String title, int count) {
            this.code = code;
            this.title = title;
            this.count = count;
        }

        int countCalls() {
            return countCalls.get();
        }

        @Override
        public String code() {
            return code;
        }

        @Override
        public int count(CurrentUser user) {
            countCalls.incrementAndGet();
            return count;
        }

        @Override
        public List<TodoItem> list(CurrentUser user, int limit) {
            if (limit == 0) return List.of();
            return List.of(
                    new TodoItem(
                            "DEMO_REQ",
                            UUID.nameUUIDFromBytes(
                                    title.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                            title,
                            title,
                            code,
                            OffsetDateTime.parse("2026-09-29T12:00:00+09:00"),
                            "/demo/requests"));
        }
    }

    static final class TestDocTypeModule implements EamModule {
        @Override
        public String code() {
            return "lc-test";
        }

        @Override
        public String name() {
            return "lifecycle 场景测试";
        }

        @Override
        public Set<String> dependsOn() {
            return Set.of();
        }

        @Override
        public boolean toggleable() {
            return false;
        }

        @Override
        public List<ModulePermissionDef> permissions() {
            return List.of();
        }

        @Override
        public List<ModuleMenuDef> menus() {
            return List.of();
        }

        @Override
        public List<ModuleRuleSetTypeDef> ruleSetTypes() {
            return List.of();
        }

        @Override
        public List<ModuleDictionaryTypeDef> dictionaryTypes() {
            return List.of();
        }

        @Override
        public List<ModuleNotifyEventDef> notifyEvents() {
            return List.of();
        }

        @Override
        public List<ModuleDocTypeDef> docTypes() {
            return List.of(
                    new ModuleDocTypeDef(
                            "LC_TEST_DOC",
                            "测试单据",
                            "demo",
                            "demo.demo_request",
                            List.of("owner_org_id"),
                            null,
                            null,
                            "LC_TEST_RULE",
                            List.of("PHOTO"),
                            "/demo/requests/{id}"));
        }

        @Override
        public List<ModuleJobDef> jobs() {
            return List.of();
        }

        @Override
        public List<ModuleExtensionDef> extensions() {
            return List.of();
        }

        @Override
        public List<ModuleSyncDatasetDef> syncDatasets() {
            return List.of();
        }

        @Override
        public String degradationNote() {
            return "仅用于单元测试";
        }
    }
}
