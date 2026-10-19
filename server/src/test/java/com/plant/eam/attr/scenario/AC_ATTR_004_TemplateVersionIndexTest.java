package com.plant.eam.attr.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.attr.api.AttrTemplateApi;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
@DisplayName("AC-ATTR-004 发布版本不可变并生成字段索引")
class AC_ATTR_004_TemplateVersionIndexTest extends DemoScenarioSupport {

    @org.springframework.beans.factory.annotation.Autowired private AttrTemplateApi attrTemplateApi;

    @Test
    @WithMockUser(authorities = {"sys:attr:view", "sys:attr:edit", "sys:attr:publish"})
    void publishCreatesIndexedImmutableVersionAndNextDraft() throws Exception {
        ensureUnit("kW");
        ensureUnit("MPa");
        MvcResult created =
                mockMvc.perform(
                                post("/api/v1/attr/templates")
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(templateRequest())))
                        .andExpect(status().isCreated())
                        .andReturn();
        JsonNode createdBody = objectMapper.readTree(created.getResponse().getContentAsString());
        UUID templateId = UUID.fromString(createdBody.path("id").asString());
        // Q-476：以受控SQL建立存量编码绑定，保留原历史精确/通用回退断言。
        jdbcTemplate.update(
                "update sys.attr_template set target_ref='PUMP_CENTRIFUGAL' where id=?",
                templateId);
        JsonNode initialVersion = createdBody.path("versions").get(0);
        UUID firstVersionId = UUID.fromString(initialVersion.path("id").asString());
        assertThat(initialVersion.path("versionNo").asInt()).isEqualTo(1);
        assertThat(initialVersion.path("status").asString()).isEqualTo("DRAFT");

        mockMvc.perform(
                        post("/api/v1/attr/versions/{id}/actions/publish", firstVersionId)
                                .with(csrf())
                                .contentType("application/json")
                                .content(objectMapper.writeValueAsString(Map.of("version", 0))))
                .andExpect(status().isOk());

        UUID genericTemplateId = createAndPublishGenericTemplate();
        assertThat(
                        attrTemplateApi
                                .templateFor("EQUIP_CLASS", "PUMP_CENTRIFUGAL")
                                .orElseThrow()
                                .templateId())
                .isEqualTo(templateId);
        assertThat(
                        attrTemplateApi
                                .templateFor("EQUIP_CLASS", "OTHER_PUMP")
                                .orElseThrow()
                                .templateId())
                .isEqualTo(genericTemplateId);
        assertThat(attrTemplateApi.templateFor("EQUIP_CLASS", null).orElseThrow().templateId())
                .isEqualTo(genericTemplateId);

        List<String> indexedPaths =
                jdbcTemplate.queryForList(
                        "select field_path from sys.attr_field_index where template_version_id = ? order by field_path",
                        String.class,
                        firstVersionId);
        assertThat(indexedPaths)
                .containsExactly(
                        "designPressure.shell",
                        "designPressure.tube",
                        "nozzles[].dn",
                        "power",
                        "records.BATTERY_REPLACE.changedAt");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select scope from sys.attr_field_index where template_version_id = ? and field_path = ?",
                                String.class,
                                firstVersionId,
                                "records.BATTERY_REPLACE.changedAt"))
                .isEqualTo("RECORD");

        MvcResult nextDraft =
                mockMvc.perform(
                                post("/api/v1/attr/templates/{id}/versions", templateId)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of("changeNote", "增加参数说明"))))
                        .andExpect(status().isCreated())
                        .andReturn();
        JsonNode nextVersion = objectMapper.readTree(nextDraft.getResponse().getContentAsString());
        assertThat(nextVersion.path("versionNo").asInt()).isEqualTo(2);
        assertThat(nextVersion.path("status").asString()).isEqualTo("DRAFT");
        assertThat(nextVersion.path("definition").toString())
                .isEqualTo(initialVersion.path("definition").toString());

        JsonNode detail =
                objectMapper.readTree(
                        mockMvc.perform(get("/api/v1/attr/templates/{id}", templateId))
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsString());
        assertThat(detail.path("currentVersionId").asString()).isEqualTo(firstVersionId.toString());
        assertThat(detail.path("versions").size()).isEqualTo(2);
        assertThat(detail.path("versions").get(0).path("status").asString()).isEqualTo("PUBLISHED");
        assertThat(detail.path("versions").get(1).path("status").asString()).isEqualTo("DRAFT");
    }

    private Map<String, Object> templateRequest() {
        return Map.of(
                "code",
                "AC_ATTR_PUMP",
                "name",
                "离心泵示例",
                "targetKind",
                "EQUIP_CLASS",
                "definition",
                definition());
    }

    static Map<String, Object> definition() {
        Map<String, Object> definition = new LinkedHashMap<>();
        definition.put("groups", List.of(Map.of("code", "general", "name", "通用参数", "sort", 1)));
        definition.put(
                "fields",
                List.of(
                        Map.ofEntries(
                                Map.entry("code", "power"),
                                Map.entry("name", "功率"),
                                Map.entry("type", "NUMBER"),
                                Map.entry("unit", "kW"),
                                Map.entry("precision", 1),
                                Map.entry("required", true),
                                Map.entry("min", 0),
                                Map.entry("max", 100000),
                                Map.entry("group", "general"),
                                Map.entry("listable", true),
                                Map.entry("searchable", true),
                                Map.entry("importable", true),
                                Map.entry("printable", true)),
                        Map.of(
                                "code",
                                "designPressure",
                                "name",
                                "设计压力",
                                "type",
                                "NUMBER",
                                "unit",
                                "MPa",
                                "paired",
                                Map.of(
                                        "sides",
                                        List.of(
                                                Map.of("code", "shell", "name", "壳程"),
                                                Map.of("code", "tube", "name", "管程"))))));
        definition.put(
                "subtables",
                List.of(
                        Map.of(
                                "code",
                                "nozzles",
                                "name",
                                "管口表",
                                "fields",
                                List.of(
                                        Map.of(
                                                "code",
                                                "dn",
                                                "name",
                                                "公称直径",
                                                "type",
                                                "INTEGER",
                                                "required",
                                                true,
                                                "min",
                                                1,
                                                "max",
                                                1000)))));
        definition.put(
                "recordTypes",
                List.of(
                        Map.of(
                                "code",
                                "BATTERY_REPLACE",
                                "name",
                                "电池更换",
                                "fields",
                                List.of(
                                        Map.of(
                                                "code",
                                                "changedAt",
                                                "name",
                                                "更换日期",
                                                "type",
                                                "DATE",
                                                "required",
                                                true)))));
        return definition;
    }

    private void ensureUnit(String code) {
        jdbcTemplate.update(
                """
                        insert into sys.cfg_dict_item (type_code, code, name, sort, builtin, enabled)
                        values ('UNIT', ?, ?, 0, false, true)
                        on conflict (type_code, code) do update set enabled = true
                        """,
                code,
                code);
    }

    private UUID createAndPublishGenericTemplate() throws Exception {
        MvcResult created =
                mockMvc.perform(
                                post("/api/v1/attr/templates")
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "code",
                                                                "AC_ATTR_PUMP_DEFAULT",
                                                                "name",
                                                                "通用泵模板",
                                                                "targetKind",
                                                                "EQUIP_CLASS",
                                                                "definition",
                                                                Map.of(
                                                                        "fields",
                                                                        List.of(
                                                                                Map.of(
                                                                                        "code",
                                                                                        "genericValue",
                                                                                        "name",
                                                                                        "通用值",
                                                                                        "type",
                                                                                        "TEXT")))))))
                        .andExpect(status().isCreated())
                        .andReturn();
        JsonNode body = objectMapper.readTree(created.getResponse().getContentAsString());
        UUID templateId = UUID.fromString(body.path("id").asString());
        UUID versionId = UUID.fromString(body.path("versions").get(0).path("id").asString());
        mockMvc.perform(
                        post("/api/v1/attr/versions/{id}/actions/publish", versionId)
                                .with(csrf())
                                .contentType("application/json")
                                .content(objectMapper.writeValueAsString(Map.of("version", 0))))
                .andExpect(status().isOk());
        return templateId;
    }
}
