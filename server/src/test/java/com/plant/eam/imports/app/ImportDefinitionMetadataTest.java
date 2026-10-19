package com.plant.eam.imports.app;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.support.*;
import org.junit.jupiter.api.*;

@DemoIntegrationTest
class ImportDefinitionMetadataTest extends DemoScenarioSupport {
    @Test
    @DisplayName("导入附件分类由实际业务定义声明，通用页面不复制资格策略")
    void qualificationOwnsCategoryMetadata() throws Exception {
        var users = createDemoUsers();
        var session = login(users.authorUsername(), users.authorPassword());
        grantUserPermission(users.authorUserId(), "sys:qual:edit");
        jdbcTemplate.update("update sys.auth_version set version=version+1 where id=1");
        mockMvc.perform(get("/api/v1/imports/defs").session(session))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$[?(@.code == 'T03_QUAL')].attachmentCategories[0]")
                                .value("QUALIFICATION"));
    }
}
