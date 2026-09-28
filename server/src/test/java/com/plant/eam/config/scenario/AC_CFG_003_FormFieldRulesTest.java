package com.plant.eam.config.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.config.api.FormDef;
import com.plant.eam.config.api.FormFieldDef;
import com.plant.eam.config.api.FormRuleApi;
import com.plant.eam.support.DemoProductionTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

@DemoProductionTest
@Import(AC_CFG_003_FormFieldRulesTest.FormTestConfiguration.class)
@DisplayName("AC-CFG-003 移动表单可调整必填且设备必填被锁定")
class AC_CFG_003_FormFieldRulesTest extends DemoScenarioSupport {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private FormRuleApi formRuleApi;
    @Autowired private JdbcTemplate jdbcTemplate;

    @Test
    @WithMockUser(authorities = "sys:form:edit")
    void mobileRequiredCanBeRelaxedExceptForLockedEquipment() throws Exception {
        mockMvc.perform(
                        put("/api/v1/config/forms/maint.wo.report/fields")
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        """
                                        {"fields":[
                                          {"fieldKey":"equipmentId","visibleWeb":true,"visibleMobile":true,"requiredWeb":true,"requiredMobile":true,"defaultSource":"SCANNED_OBJECT","sort":1},
                                          {"fieldKey":"phenomenon","visibleWeb":true,"visibleMobile":true,"requiredWeb":true,"requiredMobile":false,"defaultSource":"NONE","sort":2}
                                        ]}
                                        """))
                .andExpect(status().isOk());

        var effective =
                objectMapper.readTree(
                        mockMvc.perform(
                                        get("/api/v1/config/forms/maint.wo.report/effective")
                                                .param("channel", "MOBILE"))
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsString());
        assertThat(effective.toString()).contains("equipmentId", "phenomenon");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select required_mobile from sys.cfg_form_field where form_code = 'maint.wo.report' and field_key = 'phenomenon'",
                                Boolean.class))
                .isFalse();

        mockMvc.perform(
                        put("/api/v1/config/forms/maint.wo.report/fields")
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        """
                                        {"fields":[
                                          {"fieldKey":"equipmentId","visibleWeb":true,"visibleMobile":true,"requiredWeb":false,"requiredMobile":false,"defaultSource":"SCANNED_OBJECT","sort":1},
                                          {"fieldKey":"phenomenon","visibleWeb":true,"visibleMobile":true,"requiredWeb":true,"requiredMobile":false,"defaultSource":"NONE","sort":2}
                                        ]}
                                        """))
                .andExpect(status().isConflict());

        assertThat(formRuleApi.validate("maint.wo.report", "MOBILE", Map.of()).fieldErrors())
                .containsKey("equipmentId");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FormTestConfiguration {
        @Bean
        FormDef maintenanceFaultReportForm() {
            return new FormDef(
                    "maint.wo.report",
                    "WO",
                    List.of(
                            new FormFieldDef(
                                    "equipmentId",
                                    "设备",
                                    true,
                                    true,
                                    true,
                                    List.of("SCANNED_OBJECT")),
                            new FormFieldDef(
                                    "phenomenon", "故障现象", true, true, false, List.of("NONE"))));
        }
    }
}
