package com.plant.eam.org.scenario;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.org.support.OrgApiScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
@org.springframework.context.annotation.Import(
        AC_ORG_006_QualificationApiTest.MissingLocationProvider.class)
@DisplayName("AC-ORG-006 资格类型、授权和撤销")
class AC_ORG_006_QualificationApiTest extends OrgApiScenarioSupport {

    /** Q-436：仅此负向上下文缺提供方，保留503及原断言，生产组件不变。 */
    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false)
    static class MissingLocationProvider {
        @org.springframework.context.annotation.Bean
        static org.springframework.beans.factory.config.BeanFactoryPostProcessor
                removeLocationProvider() {
            return factory -> {
                var registry =
                        (org.springframework.beans.factory.support.DefaultListableBeanFactory)
                                factory;
                registry.removeBeanDefinition("locationOrganizationAdapter");
            };
        }
    }

    @Test
    void qualificationLifecycleEnforcesRequiredFileAndFailsClosedWithoutLocationGuard()
            throws Exception {
        OrgOperator operator = createOrgOperator();
        String qualificationType = createType(operator, "NONE", false);
        var grantResult =
                grant(operator, qualificationType, List.of())
                        .andExpect(status().isCreated())
                        .andReturn();
        JsonNode granted = objectMapper.readTree(grantResult.getResponse().getContentAsString());

        UUID qualificationId = UUID.fromString(granted.get("id").asText());
        assertEquals(operator.personId().toString(), granted.get("personId").asText());
        mockMvc.perform(
                        get("/api/v1/org/qualifications")
                                .session(operator.session())
                                .param("personId", operator.personId().toString())
                                .param("typeCode", qualificationType))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(qualificationId.toString()))
                .andExpect(jsonPath("$[0].status").value("VALID"));

        mockMvc.perform(
                        post("/api/v1/org/qualifications/{id}/actions/revoke", qualificationId)
                                .session(operator.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        granted.get("version").asLong(),
                                                        "reason",
                                                        "验收撤销"))))
                .andExpect(status().isNoContent());
        mockMvc.perform(
                        get("/api/v1/org/qualifications")
                                .session(operator.session())
                                .param("personId", operator.personId().toString())
                                .param("typeCode", qualificationType)
                                .param("status", "REVOKED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(qualificationId.toString()))
                .andExpect(jsonPath("$[0].revokedReason").value("验收撤销"));

        String requiredType = createType(operator, "NONE", true);
        grant(operator, requiredType, List.of())
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("ORG-020"));
        assertEquals(
                0,
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.org_person_qualification where person_id = ? and qual_type_code = ?",
                        Integer.class,
                        operator.personId(),
                        requiredType));

        String locationType = createType(operator, "LOCATION", false);
        grant(operator, locationType, List.of(UUID.randomUUID()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("ORG-033"));
        assertEquals(
                0,
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.org_person_qualification where person_id = ? and qual_type_code = ?",
                        Integer.class,
                        operator.personId(),
                        locationType));
    }

    private String createType(OrgOperator operator, String scopeKind, boolean requiresAttachment)
            throws Exception {
        String code = code();
        mockMvc.perform(
                        post("/api/v1/org/qualification-types")
                                .session(operator.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "code",
                                                        code,
                                                        "name",
                                                        "验收资格类型",
                                                        "category",
                                                        "CERT",
                                                        "scopeKind",
                                                        scopeKind,
                                                        "defaultValidMonths",
                                                        12,
                                                        "remindDays",
                                                        30,
                                                        "requiresAttachment",
                                                        requiresAttachment,
                                                        "enabled",
                                                        true))))
                .andExpect(status().isCreated());
        return code;
    }

    private org.springframework.test.web.servlet.ResultActions grant(
            OrgOperator operator, String typeCode, List<UUID> locationIds) throws Exception {
        return mockMvc.perform(
                post("/api/v1/org/qualifications")
                        .session(operator.session())
                        .with(csrf())
                        .contentType("application/json")
                        .content(
                                objectMapper.writeValueAsString(
                                        Map.of(
                                                "personId",
                                                operator.personId(),
                                                "typeCode",
                                                typeCode,
                                                "locationIds",
                                                locationIds,
                                                "specialtyCodes",
                                                List.of(),
                                                "validFrom",
                                                "2026-01-01",
                                                "validTo",
                                                "2027-01-01",
                                                "attachmentFileIds",
                                                List.of()))));
    }
}
