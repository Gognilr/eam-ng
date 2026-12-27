package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.asset.support.EquipmentParameterSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ATTR-001 W03 新版必填不改变旧设备原参数的解释")
class AC_ATTR_001_EquipmentParameterVersionTest extends EquipmentParameterSupport {
    private static final String DEFINITION =
            """
            {"groups":[{"code":"pump","name":"原泵体"}],
             "fields":[
             {"code":"power","name":"原功率","group":"pump","type":"NUMBER","unit":"kW","help":"内部帮助"},
             {"code":"pressure","name":"压力","type":"NUMBER","unit":"MPa","paired":{"sides":[{"code":"shell","name":"壳程"},{"code":"tube","name":"管程"}]}},
             {"code":"enabled","name":"启用","type":"BOOLEAN"},
             {"code":"count","name":"数量","type":"INTEGER"},
             {"code":"material","name":"材质","type":"TEXT","default":"不可补入"},
             {"code":"medium","name":"介质","type":"DICT","dictType":"MEDIUM","multiple":true}],
             "subtables":[{"code":"parts","name":"内部子表","fields":[]}]}""";
    private static final String VALUES =
            """
            {"unknown":"旧键私值","medium":["B","A"],"count":0,"enabled":false,
             "pressure":{"tube":0.00,"other":"未知侧值","shell":1.2300},
             "power":9007199254740993.1234567890123400}""";

    @Test
    void retiredOriginalKeepsOrderScaleAndValuesEvenAfterPublication() throws Exception {
        bind(DEFINITION, VALUES);
        UUID next = UUID.randomUUID();
        authzJdbc.update(
                """
                insert into sys.attr_template_version(id,template_id,version_no,status,definition)
                values(?,?,2,'PUBLISHED','{"fields":[{"code":"power","name":"新版参数","type":"NUMBER","unit":"W"},{"code":"newField","name":"新版必填","type":"TEXT","required":true}]}')
                """,
                next,
                template);
        authzJdbc.update(
                "update sys.attr_template set current_version_id=?,enabled=true where id=?",
                next,
                template);
        var before = row();
        var body =
                parameters()
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.equipmentId").value(asset.toString()))
                        .andExpect(jsonPath("$.version").value(7))
                        .andExpect(jsonPath("$.attrVersionId").value(original.toString()))
                        .andExpect(jsonPath("$.parameters.length()").value(7))
                        .andExpect(jsonPath("$.parameters[0].groupName").value("原泵体"))
                        .andExpect(jsonPath("$.parameters[0].name").value("原功率"))
                        .andExpect(jsonPath("$.parameters[0].unit").value("kW"))
                        .andExpect(
                                jsonPath("$.parameters[0].values[0]")
                                        .value("9007199254740993.1234567890123400"))
                        .andExpect(jsonPath("$.parameters[1].name").value("压力（壳程）"))
                        .andExpect(jsonPath("$.parameters[1].unit").value("MPa"))
                        .andExpect(jsonPath("$.parameters[1].values[0]").value("1.2300"))
                        .andExpect(jsonPath("$.parameters[2].name").value("压力（管程）"))
                        .andExpect(jsonPath("$.parameters[2].values[0]").value("0.00"))
                        .andExpect(jsonPath("$.parameters[3].values[0]").value("false"))
                        .andExpect(jsonPath("$.parameters[4].values[0]").value("0"))
                        .andExpect(jsonPath("$.parameters[5].values").isEmpty())
                        .andExpect(jsonPath("$.parameters[6].values[0]").value("B"))
                        .andExpect(jsonPath("$.parameters[6].values[1]").value("A"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(body)
                .doesNotContain(
                        "新版",
                        "不可补入",
                        "旧键私值",
                        "未知侧值",
                        "内部",
                        "unknown",
                        "fields",
                        "default",
                        "power",
                        next.toString(),
                        template.toString());
        assertThat(row()).isEqualTo(before);
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", asset).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attrs.unknown").value("旧键私值"))
                .andExpect(jsonPath("$.attrVersionId").value(original.toString()))
                .andExpect(jsonPath("$.parameters").doesNotExist());
        mockMvc.perform(get("/api/v1/attr/templates/{id}", template).session(session))
                .andExpect(status().isForbidden());
    }

    @Test
    void publishedExactBindingAlsoWorksWithoutTemplatePermission() throws Exception {
        bind(DEFINITION, VALUES);
        authzJdbc.update(
                "update sys.attr_template_version set status='PUBLISHED' where id=?", original);
        authzJdbc.update(
                "update sys.attr_template set current_version_id=?,enabled=true where id=?",
                original,
                template);
        parameters()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.parameters[0].name").value("原功率"))
                .andExpect(jsonPath("$.attrVersionId").value(original.toString()));
    }

    private String row() {
        return authzJdbc.queryForObject(
                "select to_jsonb(e)::text from asset.equipment e where id=?", String.class, asset);
    }

    @Test
    void retainsGenericBindingOnDisabledTemplate() throws Exception {
        bind(DEFINITION, VALUES);
        authzJdbc.update("update sys.attr_template set target_ref=null where id=?", template);
        parameters()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.parameters[0].name").value("原功率"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"missing", "foreign", "wrongKind", "draft", "ambiguous", "unknownGroup"})
    void noFallbackAndNoMetadataOnInvalidSource(String kind) throws Exception {
        bind(DEFINITION, VALUES);
        switch (kind) {
            case "missing" ->
                    authzJdbc.update(
                            "update asset.equipment set attr_version_id=null where id=?", asset);
            case "foreign" ->
                    authzJdbc.update(
                            "update sys.attr_template set target_ref=? where id=?",
                            UUID.randomUUID().toString(),
                            template);
            case "wrongKind" ->
                    authzJdbc.update(
                            "update sys.attr_template set target_kind='SE_REG' where id=?",
                            template);
            case "draft" ->
                    authzJdbc.update(
                            "update sys.attr_template_version set status='DRAFT' where id=?",
                            original);
            case "ambiguous" ->
                    authzJdbc.update(
                            "update sys.attr_template_version set definition=jsonb_set(definition,'{fields,1,code}',to_jsonb('power'::text)) where id=?",
                            original);
            case "unknownGroup" ->
                    authzJdbc.update(
                            "update sys.attr_template_version set definition=jsonb_set(definition,'{fields,0,group}',to_jsonb('other'::text)) where id=?",
                            original);
            default -> throw new AssertionError();
        }
        String body =
                parameters()
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.parameters").isEmpty())
                        .andExpect(jsonPath("$.attrVersionId").doesNotExist())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(body)
                .doesNotContain(
                        "内部", "原功率", "旧键私值", "9007199", original.toString(), template.toString());
    }
}
