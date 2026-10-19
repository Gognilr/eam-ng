package com.plant.eam.org.scenario;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.org.support.OrgApiScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

@DemoIntegrationTest
@DisplayName("AC-ORG-004 人员范围过滤与手机号脱敏")
class AC_ORG_004_PersonScopeAndMaskingTest extends OrgApiScenarioSupport {

    @Autowired private JdbcTemplate jdbcTemplate;

    @Test
    void personApiFiltersByOrganizationAndReturnsOnlyMaskedMobile() throws Exception {
        OrgOperator operator = createOrgOperator();
        String empNo = code();
        String mobile = "13800001234";
        var response =
                mockMvc.perform(
                                post("/api/v1/org/persons")
                                        .session(operator.session())
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "empNo",
                                                                empNo,
                                                                "name",
                                                                "范围内人员",
                                                                "personType",
                                                                "EMPLOYEE",
                                                                "orgUnitId",
                                                                operator.orgUnitId(),
                                                                "specialtyCodes",
                                                                java.util.List.of(),
                                                                "mobile",
                                                                mobile))))
                        .andExpect(status().isCreated())
                        .andReturn();
        var created = objectMapper.readTree(response.getResponse().getContentAsString());
        UUID personId = UUID.fromString(created.get("id").asString());
        org.junit.jupiter.api.Assertions.assertEquals(
                "*******1234", created.get("mobileMasked").asString());

        String encrypted =
                jdbcTemplate.queryForObject(
                        "select mobile_enc from sys.org_person where id = ?",
                        String.class,
                        personId);
        String mobileHash =
                jdbcTemplate.queryForObject(
                        "select mobile_hash from sys.org_person where id = ?",
                        String.class,
                        personId);
        org.junit.jupiter.api.Assertions.assertNotEquals(mobile, encrypted);
        org.junit.jupiter.api.Assertions.assertTrue(encrypted.startsWith("v1:"));
        org.junit.jupiter.api.Assertions.assertNotNull(mobileHash);

        UUID outOfScopePersonId = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into sys.org_person (id, emp_no, name, org_unit_id) values (?, ?, ?, ?)",
                outOfScopePersonId,
                code(),
                "范围外人员",
                operator.otherOrgUnitId());
        mockMvc.perform(
                        get("/api/v1/org/persons/{id}", outOfScopePersonId)
                                .session(operator.session()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/org/persons").session(operator.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", not(hasItem(outOfScopePersonId.toString()))));
        mockMvc.perform(
                        post("/api/v1/org/persons")
                                .session(operator.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "empNo",
                                                        code(),
                                                        "name",
                                                        "越权创建人员",
                                                        "personType",
                                                        "EMPLOYEE",
                                                        "orgUnitId",
                                                        operator.otherOrgUnitId()))))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/org/persons/{id}", personId).session(operator.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mobileMasked").value("*******1234"));
        mockMvc.perform(get("/api/v1/org/persons/options").session(operator.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem(operator.personId().toString())))
                .andExpect(jsonPath("$[*].id", not(hasItem(outOfScopePersonId.toString()))));
    }
}
