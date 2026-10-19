package com.plant.eam.attr.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.attr.api.AttrTemplateApi;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
@DisplayName("AC-ATTR-005 属性校验遵守模板类型范围并清理未声明字段")
class AC_ATTR_005_AttributeValidationTest extends DemoScenarioSupport {

    @Autowired private AttrTemplateApi attrTemplateApi;

    @Test
    @WithMockUser(authorities = {"sys:attr:edit", "sys:attr:publish"})
    void validatesPrecisionRangesEnumsAndDictionaryValues() throws Exception {
        MvcResult created =
                mockMvc.perform(
                                post("/api/v1/attr/templates")
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "code",
                                                                "AC_ATTR_VALIDATION",
                                                                "name",
                                                                "属性校验示例",
                                                                "targetKind",
                                                                "EQUIP_CLASS",
                                                                "definition",
                                                                definition()))))
                        .andExpect(status().isCreated())
                        .andReturn();
        JsonNode createdBody = objectMapper.readTree(created.getResponse().getContentAsString());
        // Q-476：此处为旧编码绑定夹具；新精确入口由真实IAM/分类测试覆盖。
        jdbcTemplate.update(
                "update sys.attr_template set target_ref='AC_ATTR_VALIDATION' where id=?",
                UUID.fromString(createdBody.path("id").asString()));
        UUID versionId = UUID.fromString(createdBody.path("versions").get(0).path("id").asString());
        mockMvc.perform(
                        post("/api/v1/attr/versions/{id}/actions/publish", versionId)
                                .with(csrf())
                                .contentType("application/json")
                                .content(objectMapper.writeValueAsString(Map.of("version", 0))))
                .andExpect(status().isOk());

        var valid =
                attrTemplateApi.validate(
                        versionId,
                        objectMapper.readTree(
                                "{\"power\":45.6,\"medium\":\"MECH\",\"specialty\":\"MECH\"}"),
                        false);
        assertThat(valid.valid()).isTrue();
        assertThat(valid.errors()).isEmpty();

        var invalid =
                attrTemplateApi.validate(
                        versionId,
                        objectMapper.readTree(
                                "{\"power\":123.45,\"medium\":\"UNKNOWN\",\"specialty\":\"UNKNOWN\"}"),
                        false);
        assertThat(invalid.valid()).isFalse();
        assertThat(invalid.errors())
                .extracting(error -> error.fieldPath())
                .contains("power", "medium", "specialty");

        JsonNode normalized =
                attrTemplateApi.normalize(
                        versionId,
                        objectMapper.readTree(
                                "{\"power\":45.6,\"medium\":\"MECH\",\"specialty\":\"MECH\",\"undeclared\":\"移除\"}"));
        assertThat(normalized.has("undeclared")).isFalse();
        assertThat(normalized.path("power").decimalValue())
                .isEqualByComparingTo(BigDecimal.valueOf(45.6));
        assertThat(normalized.path("medium").asString()).isEqualTo("MECH");

        var missingRequired =
                attrTemplateApi.validate(versionId, objectMapper.createObjectNode(), false);
        assertThat(missingRequired.valid()).isFalse();
        assertThat(missingRequired.errors())
                .extracting(error -> error.fieldPath())
                .contains("power");
        assertThat(
                        attrTemplateApi
                                .validate(versionId, objectMapper.createObjectNode(), true)
                                .valid())
                .isTrue();
        var explicitNull =
                attrTemplateApi.validate(
                        versionId, objectMapper.readTree("{\"power\":null}"), true);
        assertThat(explicitNull.valid()).isFalse();
        assertThat(explicitNull.errors()).extracting(error -> error.fieldPath()).contains("power");

        var typedValues =
                attrTemplateApi.validate(
                        versionId,
                        objectMapper.readTree(
                                "{\"power\":45.6,\"medium\":\"MECH\",\"specialty\":\"MECH\","
                                        + "\"title\":\"流程液\",\"inspectionNote\":\"定期检查\","
                                        + "\"checkedAt\":\"2026-09-28\","
                                        + "\"recordedAt\":\"2026-09-28T18:00:00+09:00\","
                                        + "\"verified\":true,\"equipmentRef\":\""
                                        + UUID.randomUUID()
                                        + "\",\"attachments\":[\""
                                        + UUID.randomUUID()
                                        + "\"],\"seals\":[\"MECH\",\"PACKING\"]}"),
                        false);
        assertThat(typedValues.valid()).isTrue();
        assertThat(typedValues.errors()).isEmpty();

        var nozzleValues =
                attrTemplateApi.validateScope(
                        versionId,
                        "SUBTABLE",
                        "nozzles",
                        objectMapper.readTree("{\"dn\":50,\"undeclared\":true}"),
                        false);
        assertThat(nozzleValues.valid()).isTrue();
        JsonNode normalizedNozzle =
                attrTemplateApi.normalizeScope(
                        versionId,
                        "SUBTABLE",
                        "nozzles",
                        objectMapper.readTree("{\"dn\":50,\"undeclared\":true}"));
        assertThat(normalizedNozzle.has("undeclared")).isFalse();

        var recordValues =
                attrTemplateApi.validateScope(
                        versionId,
                        "RECORD",
                        "BATTERY_REPLACE",
                        objectMapper.readTree(
                                "{\"changedAt\":\"2026-09-28\",\"inspector\":\""
                                        + UUID.randomUUID()
                                        + "\"}"),
                        false);
        assertThat(recordValues.valid()).isTrue();
        var invalidRecord =
                attrTemplateApi.validateScope(
                        versionId,
                        "RECORD",
                        "BATTERY_REPLACE",
                        objectMapper.readTree(
                                "{\"changedAt\":\"28/09/2026\",\"inspector\":\"not-a-uuid\"}"),
                        false);
        assertThat(invalidRecord.valid()).isFalse();
        assertThat(invalidRecord.errors())
                .extracting(error -> error.fieldPath())
                .contains("changedAt", "inspector");
    }

    private static Map<String, Object> definition() {
        return Map.of(
                "groups",
                List.of(Map.of("code", "general", "name", "通用参数", "sort", 1)),
                "fields",
                List.of(
                        Map.of(
                                "code",
                                "power",
                                "name",
                                "功率",
                                "type",
                                "NUMBER",
                                "precision",
                                1,
                                "required",
                                true,
                                "min",
                                0,
                                "max",
                                100),
                        Map.of(
                                "code",
                                "medium",
                                "name",
                                "介质",
                                "type",
                                "ENUM",
                                "options",
                                List.of(
                                        Map.of("code", "MECH", "name", "机械密封介质"),
                                        Map.of("code", "PACKING", "name", "填料介质"))),
                        Map.of(
                                "code",
                                "specialty",
                                "name",
                                "专业",
                                "type",
                                "DICT",
                                "dictType",
                                "SPECIALTY"),
                        Map.of("code", "title", "name", "名称", "type", "TEXT"),
                        Map.of("code", "inspectionNote", "name", "说明", "type", "TEXTAREA"),
                        Map.of("code", "checkedAt", "name", "检查日期", "type", "DATE"),
                        Map.of("code", "recordedAt", "name", "登记时间", "type", "DATETIME"),
                        Map.of("code", "verified", "name", "已确认", "type", "BOOLEAN"),
                        Map.of("code", "equipmentRef", "name", "关联设备", "type", "REF_EQUIPMENT"),
                        Map.of("code", "attachments", "name", "附件", "type", "FILE"),
                        Map.of(
                                "code",
                                "seals",
                                "name",
                                "密封型式",
                                "type",
                                "ENUM",
                                "multiple",
                                true,
                                "options",
                                List.of(
                                        Map.of("code", "MECH", "name", "机械密封"),
                                        Map.of("code", "PACKING", "name", "填料密封")))),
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
                                                1000)))),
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
                                                true),
                                        Map.of(
                                                "code",
                                                "inspector",
                                                "name",
                                                "检查人",
                                                "type",
                                                "REF_PERSON")))));
    }
}
