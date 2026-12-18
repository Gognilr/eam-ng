package com.plant.eam.config.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleDocTypeDef;
import com.plant.eam.common.module.ModuleExtensionDef;
import com.plant.eam.common.module.ModuleJobDef;
import com.plant.eam.common.module.ModuleMenuDef;
import com.plant.eam.common.module.ModuleNotifyEventDef;
import com.plant.eam.common.module.ModulePermissionDef;
import com.plant.eam.common.module.ModuleRuleSetTypeDef;
import com.plant.eam.common.module.ModuleSyncDatasetDef;
import com.plant.eam.common.module.RuleHitPolicy;
import com.plant.eam.config.api.DictionaryItemView;
import com.plant.eam.config.api.DictionaryTypeView;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
@DisplayName("AC-CFG-004 配置包显示差异且导入规则保持草稿")
@Import(AC_CFG_004_ConfigPackageDraftImportTest.RuleTypeTestConfiguration.class)
class AC_CFG_004_ConfigPackageDraftImportTest extends DemoScenarioSupport {

    private static final String RULE_CODE = "TEST_CONFIG_IMPORT";

    @Test
    void packagePreviewShowsDifferenceAndApplyCreatesRuleDraft() throws Exception {
        DemoUsers users = createDemoUsers();
        UUID roleId =
                jdbcTemplate.queryForObject(
                        "select apr.role_id from sys.auth_post_role apr join sys.org_person_post assignment on assignment.post_id = apr.post_id where assignment.person_id = (select person_id from sys.iam_user where id = ?) limit 1",
                        UUID.class,
                        users.authorUserId());
        UUID approverRoleId =
                jdbcTemplate.queryForObject(
                        "select apr.role_id from sys.auth_post_role apr join sys.org_person_post assignment on assignment.post_id = apr.post_id where assignment.person_id = (select person_id from sys.iam_user where id = ?) limit 1",
                        UUID.class,
                        users.approverUserId());
        for (String permission : List.of("sys:package:import", "sys:package:export")) {
            jdbcTemplate.update(
                    "insert into sys.auth_role_permission (role_id, permission_code) values (?, ?) on conflict do nothing",
                    roleId,
                    permission);
            jdbcTemplate.update(
                    "insert into sys.auth_role_permission (role_id, permission_code) values (?, ?) on conflict do nothing",
                    approverRoleId,
                    permission);
        }
        MockHttpSession session = login(users.authorUsername(), users.authorPassword());

        String ruleCode = RULE_CODE;
        MvcResult upload =
                mockMvc.perform(
                                multipart("/api/v1/file/files")
                                        .file(
                                                new MockMultipartFile(
                                                        "file",
                                                        "test-config.zip",
                                                        "application/zip",
                                                        packageBytes(ruleCode)))
                                        .param("category", "PACKAGE")
                                        .session(session)
                                        .with(csrf()))
                        .andExpect(status().isOk())
                        .andReturn();
        UUID fileId =
                UUID.fromString(
                        objectMapper
                                .readTree(upload.getResponse().getContentAsString())
                                .path("id")
                                .asString());

        mockMvc.perform(
                        post("/api/v1/config/packages/preview")
                                .session(login(users.approverUsername(), users.approverPassword()))
                                .with(csrf())
                                .contentType("application/json")
                                .content(objectMapper.writeValueAsString(Map.of("fileId", fileId))))
                .andExpect(status().isNotFound());

        MvcResult preview =
                mockMvc.perform(
                                post("/api/v1/config/packages/preview")
                                        .session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of("fileId", fileId))))
                        .andExpect(status().isOk())
                        .andReturn();
        JsonNode body = objectMapper.readTree(preview.getResponse().getContentAsString());
        UUID packageId = UUID.fromString(body.path("id").asString());
        assertThat(body.toString()).contains(ruleCode, "NEW");

        mockMvc.perform(
                        post("/api/v1/config/packages/{id}/actions/apply", packageId)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "selectedItems",
                                                        Map.of("rule", List.of(ruleCode))))))
                .andExpect(status().isNoContent());

        String status =
                jdbcTemplate.queryForObject(
                        "select v.status from sys.rule_set s join sys.rule_set_version v on v.rule_set_id = s.id where s.type_code = ? order by v.version_no desc limit 1",
                        String.class,
                        ruleCode);
        assertThat(status).isEqualTo("DRAFT");

        MvcResult asyncExport =
                mockMvc.perform(
                                post("/api/v1/config/packages/export")
                                        .session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of("selectedItems", Map.of()))))
                        .andExpect(request().asyncStarted())
                        .andReturn();
        MvcResult export =
                mockMvc.perform(asyncDispatch(asyncExport)).andExpect(status().isOk()).andReturn();
        JsonNode exportBody = objectMapper.readTree(export.getResponse().getContentAsString());
        assertThat(exportBody.path("fileId").asString()).isNotBlank();
        assertThat(exportBody.path("packageName").asString()).endsWith(".zip");
        assertThat(exportBody.path("counts").isObject()).isTrue();

        MvcResult exportedPreview =
                mockMvc.perform(
                                post("/api/v1/config/packages/preview")
                                        .session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "fileId",
                                                                UUID.fromString(
                                                                        exportBody
                                                                                .path("fileId")
                                                                                .asString())))))
                        .andReturn();
        assertThat(exportedPreview.getResponse().getStatus())
                .withFailMessage(
                        "导出配置包再次预览失败：%s", exportedPreview.getResponse().getContentAsString())
                .isEqualTo(200);
        assertThat(
                        objectMapper
                                .readTree(exportedPreview.getResponse().getContentAsString())
                                .path("id")
                                .asString())
                .isNotBlank();
    }

    @Test
    @DisplayName("WP-3.7 维修默认项从配置包预览后按选择导入，保留父节点与跟进标记")
    void selectedMaintenanceDefaultsRoundTripThroughConfigurationPackage() throws Exception {
        DemoUsers users = createDemoUsers();
        UUID role =
                jdbcTemplate.queryForObject(
                        "select apr.role_id from sys.auth_post_role apr join sys.org_person_post a"
                                + " on a.post_id=apr.post_id where a.person_id=(select person_id from"
                                + " sys.iam_user where id=?) limit 1",
                        UUID.class,
                        users.authorUserId());
        jdbcTemplate.update(
                "insert into sys.auth_role_permission (role_id, permission_code) values (?,"
                        + " 'sys:package:import') on conflict do nothing",
                role);
        var session = login(users.authorUsername(), users.authorPassword());
        var rows = new ArrayList<JsonNode>();
        for (var type : List.of("FAULT_CAUSE", "FAULT_MEASURE")) {
            var seed =
                    new ClassPathResource("db/seed/default/config/dict/" + type + ".json")
                            .getContentAsByteArray();
            objectMapper.readTree(seed).forEach(rows::add);
        }
        assertThat(rows).hasSize(12);
        var file =
                new MockMultipartFile(
                        "file",
                        "fault-defaults.zip",
                        "application/zip",
                        packageBytes(
                                "dictionary",
                                "dictionary/dicts.json",
                                rows.size(),
                                objectMapper.writeValueAsBytes(rows)));
        var uploaded =
                mockMvc.perform(
                                multipart("/api/v1/file/files")
                                        .file(file)
                                        .param("category", "PACKAGE")
                                        .session(session)
                                        .with(csrf()))
                        .andExpect(status().isOk())
                        .andReturn();
        var fileId =
                objectMapper
                        .readTree(uploaded.getResponse().getContentAsByteArray())
                        .path("id")
                        .asString();
        var preview =
                mockMvc.perform(
                                post("/api/v1/config/packages/preview")
                                        .session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of("fileId", fileId))))
                        .andExpect(status().isOk())
                        .andReturn();
        var packageId =
                objectMapper
                        .readTree(preview.getResponse().getContentAsByteArray())
                        .path("id")
                        .asString();
        assertThat(maintenanceItems(session, "FAULT_MEASURE")).isEmpty();
        mockMvc.perform(
                        post("/api/v1/config/packages/{id}/actions/apply", packageId)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "selectedItems",
                                                        Map.of(
                                                                "dictionary",
                                                                rows.stream()
                                                                        .map(
                                                                                r ->
                                                                                        r.path(
                                                                                                        "code")
                                                                                                .asString())
                                                                        .toList())))))
                .andExpect(status().isNoContent());
        assertThat(maintenanceItems(session, "FAULT_CAUSE"))
                .filteredOn(i -> !i.builtin())
                .allSatisfy(i -> assertThat(i.parentCode()).isEqualTo("OPERATION"))
                .extracting(DictionaryItemView::code)
                .containsExactlyInAnyOrder("OVERLOAD", "MISOPERATION");
        var measures = maintenanceItems(session, "FAULT_MEASURE");
        assertThat(measures)
                .noneMatch(DictionaryItemView::builtin)
                .extracting(DictionaryItemView::code)
                .containsExactly(
                        "REPLACE",
                        "REPAIR",
                        "ADJUST",
                        "CLEAN",
                        "TIGHTEN",
                        "LUBRICATE",
                        "WELD",
                        "CALIBRATE",
                        "TEMP_FIX",
                        "OTHER");
        assertThat(measures)
                .filteredOn(i -> Boolean.TRUE.equals(i.extra().get("followUp")))
                .extracting(DictionaryItemView::code)
                .containsExactly("TEMP_FIX");
    }

    private List<DictionaryItemView> maintenanceItems(MockHttpSession session, String type)
            throws Exception {
        var response =
                mockMvc.perform(get("/api/v1/config/dicts").session(session))
                        .andExpect(status().isOk())
                        .andReturn();
        var dictionaries =
                objectMapper.readValue(
                        response.getResponse().getContentAsByteArray(), DictionaryTypeView[].class);
        return Arrays.stream(dictionaries)
                .filter(d -> d.code().equals(type))
                .findFirst()
                .orElseThrow()
                .items();
    }

    @Test
    @DisplayName("AC-CFG-004 普通编码规则包预览拒绝空编码段，仍允许合法包省略可选启用字段")
    void numberRulePreviewRejectsEmptySegmentsBeforeSelectableDiff() throws Exception {
        DemoUsers users = createDemoUsers();
        UUID roleId =
                jdbcTemplate.queryForObject(
                        "select apr.role_id from sys.auth_post_role apr join sys.org_person_post"
                                + " assignment on assignment.post_id = apr.post_id where"
                                + " assignment.person_id = (select person_id from sys.iam_user where id"
                                + " = ?) limit 1",
                        UUID.class,
                        users.authorUserId());
        jdbcTemplate.update(
                "insert into sys.auth_role_permission (role_id, permission_code) values (?, ?) on"
                        + " conflict do nothing",
                roleId,
                "sys:package:import");
        MockHttpSession session = login(users.authorUsername(), users.authorPassword());
        String code = "ZZ_IMPORT_PREVIEW_RULE";
        Integer previewsBefore =
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.cfg_package_log where created_by=? and"
                                + " direction='IMPORT'",
                        Integer.class,
                        users.authorUserId());

        UUID invalid =
                uploadNumberRule(
                        session,
                        """
                        [{"code":"%s","name":"导入夹具","content":{"segments":[]}}]
                        """
                                .formatted(code));
        MvcResult failed =
                mockMvc.perform(
                                post("/api/v1/config/packages/preview")
                                        .session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of("fileId", invalid))))
                        .andExpect(status().isUnprocessableEntity())
                        .andReturn();
        assertThat(failed.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                .contains("CFG-007", "编码规则缺少编码段")
                .doesNotContain("\"diff\"");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.cfg_package_log where created_by=? and"
                                        + " direction='IMPORT'",
                                Integer.class,
                                users.authorUserId()))
                .isEqualTo(previewsBefore);

        UUID valid =
                uploadNumberRule(
                        session,
                        """
                        [{"code":"%s","name":"导入夹具","content":{"segments":[{"type":"SEQ","width":4,"reset":"NONE"}]}}]
                        """
                                .formatted(code));
        MvcResult result =
                mockMvc.perform(
                                post("/api/v1/config/packages/preview")
                                        .session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of("fileId", valid))))
                        .andExpect(status().isOk())
                        .andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(body.path("diff").size()).isOne();
        assertThat(body.path("diff").path(0).path("changeType").asString()).isEqualTo("NEW");
        assertThat(body.path("diff").path(0).path("code").asString()).isEqualTo(code);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.cfg_number_rule where code=?",
                                Integer.class,
                                code))
                .isZero();

        mockMvc.perform(
                        post(
                                        "/api/v1/config/packages/{id}/actions/apply",
                                        body.path("id").asString())
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "selectedItems",
                                                        Map.of("number-rule", List.of(code))))))
                .andExpect(status().isNoContent());
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select enabled from sys.cfg_number_rule where code=?",
                                Boolean.class,
                                code))
                .isTrue();
    }

    private UUID uploadNumberRule(MockHttpSession session, String json) throws Exception {
        MvcResult upload =
                mockMvc.perform(
                                multipart("/api/v1/file/files")
                                        .file(
                                                new MockMultipartFile(
                                                        "file",
                                                        "number-rule-test.zip",
                                                        "application/zip",
                                                        packageBytes(
                                                                "number-rule",
                                                                "number-rule/number-rules.json",
                                                                1,
                                                                json.getBytes(
                                                                        java.nio.charset
                                                                                .StandardCharsets
                                                                                .UTF_8))))
                                        .param("category", "PACKAGE")
                                        .session(session)
                                        .with(csrf()))
                        .andExpect(status().isOk())
                        .andReturn();
        return UUID.fromString(
                objectMapper
                        .readTree(upload.getResponse().getContentAsString())
                        .path("id")
                        .asString());
    }

    private static byte[] packageBytes(String ruleCode) throws Exception {
        String sectionPath = "rule/rules.json";
        byte[] section =
                """
                [{"code":"%s","name":"导入测试规则","content":{"hitPolicy":"FIRST","rows":[{"seq":1,"name":"兜底","condition":{"always":true},"outputs":{}}]}}]
                """
                        .formatted(ruleCode)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return packageBytes("rule", sectionPath, 1, section);
    }

    private static byte[] packageBytes(String type, String sectionPath, int count, byte[] section)
            throws Exception {
        String sha256 =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(section));
        String manifest =
                """
                {"sourceEnv":"TEST","exportedAt":"2026-09-28T00:00:00+08:00","systemVersion":"0.1.0","counts":{"%s":%d},"checksums":{"%s":"%s"}}
                """
                        .formatted(type, count, sectionPath, sha256);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write(manifest.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry(sectionPath));
            zip.write(section);
            zip.closeEntry();
        }
        return output.toByteArray();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class RuleTypeTestConfiguration {

        @Bean
        EamModule testRuleType() {
            return new EamModule() {
                @Override
                public String code() {
                    return "config-test";
                }

                @Override
                public String name() {
                    return "配置包验收规则类型";
                }

                @Override
                public java.util.Set<String> dependsOn() {
                    return java.util.Set.of();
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
                    return List.of(
                            new ModuleRuleSetTypeDef(
                                    RULE_CODE,
                                    "配置包导入验收规则",
                                    "CONFIG_PACKAGE_TEST",
                                    List.of(),
                                    List.of(),
                                    java.util.Set.of(RuleHitPolicy.FIRST),
                                    RuleHitPolicy.FIRST,
                                    "AC-CFG-004"));
                }

                @Override
                public List<com.plant.eam.common.module.ModuleDictionaryTypeDef> dictionaryTypes() {
                    return List.of();
                }

                @Override
                public List<ModuleNotifyEventDef> notifyEvents() {
                    return List.of();
                }

                @Override
                public List<ModuleDocTypeDef> docTypes() {
                    return List.of();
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
                    return "仅用于配置包场景测试";
                }
            };
        }
    }
}
