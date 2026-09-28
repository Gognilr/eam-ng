package com.plant.eam.org.scenario;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.org.support.OrgScenarioSupport;
import com.plant.eam.support.DemoProductionTest;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@DemoProductionTest
@DisplayName("AC-ORG-001 组织改名保留类型、标签与变更历史")
class AC_ORG_001_OrganizationHistoryTest extends OrgScenarioSupport {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;

    @Test
    @WithMockUser(authorities = "sys:org:edit")
    void renameKeepsTypeAndTagsAndWritesChangeHistory() throws Exception {
        String orgTypeCode = code();
        String tagCode = code();
        String initialName = "组织-" + code();
        String renamed = "改名-" + code();
        addOrgTypeWithCode(orgTypeCode, initialName);
        jdbcTemplate.update(
                "insert into sys.org_tag (code, name, unique_organization, enabled) values (?, ?, true, true)",
                tagCode,
                tagCode);

        MvcResult created =
                mockMvc.perform(
                                post("/api/v1/org/units")
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                """
                                                {"name":"%s","typeCode":"%s"}
                                                """
                                                        .formatted(initialName, orgTypeCode)))
                        .andExpect(status().isCreated())
                        .andReturn();
        var unit = objectMapper.readTree(created.getResponse().getContentAsString());
        UUID unitId = UUID.fromString(unit.get("id").asString());
        long version = unit.get("version").asLong();

        mockMvc.perform(
                        post("/api/v1/org/units/{id}/actions/set-tags", unitId)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        """
                                        {"version":%d,"tagCodes":["%s"]}
                                        """
                                                .formatted(version, tagCode)))
                .andExpect(status().isNoContent());

        mockMvc.perform(
                        put("/api/v1/org/units/{id}", unitId)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        """
                                        {"version":%d,"name":"%s","typeCode":"%s","sort":0}
                                        """
                                                .formatted(version + 1, renamed, orgTypeCode)))
                .andExpect(status().isOk());

        Integer historyCount =
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.org_change_log where unit_id = ? and change_type = 'RENAME' and before_value is not null and after_value is not null",
                        Integer.class,
                        unitId);
        String savedType =
                jdbcTemplate.queryForObject(
                        "select type_code from sys.org_unit where id = ?", String.class, unitId);
        Integer savedTagCount =
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.org_unit_tag where unit_id = ? and tag_code = ?",
                        Integer.class,
                        unitId,
                        tagCode);

        org.junit.jupiter.api.Assertions.assertEquals(orgTypeCode, savedType);
        org.junit.jupiter.api.Assertions.assertEquals(1, savedTagCount);
        org.junit.jupiter.api.Assertions.assertTrue(historyCount != null && historyCount >= 1);
    }

    private void addOrgTypeWithCode(String typeCode, String name) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into sys.org_type (id, code, name) values (?, ?, ?)", id, typeCode, name);
    }
}
