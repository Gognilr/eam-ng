package com.plant.eam.config.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.config.api.DictionaryTypeView;
import com.plant.eam.support.DemoProductionTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.test.context.support.WithMockUser;

@DemoProductionTest
@DisplayName("AC-CFG-001 字典改名保留编码且内置项不可删除")
class AC_CFG_001_DictionaryNaturalKeysTest extends DemoScenarioSupport {

    @Test
    void moduleDeclaredDictionaryMetadataIsSynchronizedByConfig() {
        var type =
                jdbcTemplate.queryForMap(
                        "select code, name, module_code, hierarchical, items_editable from sys.cfg_dict_type where code = 'SPECIALTY'");
        assertThat(type)
                .containsEntry("name", "专业")
                .containsEntry("module_code", "org")
                .containsEntry("hierarchical", false)
                .containsEntry("items_editable", true);

        var items =
                jdbcTemplate.queryForList(
                        "select code, name, builtin from sys.cfg_dict_item where type_code = 'SPECIALTY' order by sort, code");
        assertThat(items)
                .extracting(row -> row.get("code"))
                .containsExactly("MECH", "STATIC", "ELEC", "INST");
        assertThat(items).allSatisfy(row -> assertThat(row.get("builtin")).isEqualTo(true));
    }

    @Test
    @WithMockUser
    @DisplayName("AC-CFG-001 T07/T09 字典类型按所属模块登记，分类与目录项由企业维护")
    void assetImportDictionariesHaveDistinctOwnersAndNoBuiltinItems() throws Exception {
        var body =
                mockMvc.perform(get("/api/v1/config/dicts"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsByteArray();
        var dictionaries = objectMapper.readValue(body, DictionaryTypeView[].class);
        assertThat(dictionaries)
                .filteredOn(d -> "ASSET_CATEGORY".equals(d.code()) || "SE_CATALOG".equals(d.code()))
                .allSatisfy(d -> assertThat(d.items()).noneMatch(item -> item.builtin()))
                .extracting(
                        DictionaryTypeView::code,
                        DictionaryTypeView::moduleCode,
                        DictionaryTypeView::hierarchical,
                        DictionaryTypeView::itemsEditable)
                .containsExactlyInAnyOrder(
                        tuple("ASSET_CATEGORY", "asset", false, true),
                        tuple("SE_CATALOG", "specialty", true, true));
    }

    @Test
    @WithMockUser
    @DisplayName("WP-3.7 维修原因和措施由原字典入口提供，不把企业默认项误作内置")
    void maintenanceDictionariesExposeOnlySpecifiedBuiltinCauses() throws Exception {
        var body =
                mockMvc.perform(get("/api/v1/config/dicts"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsByteArray();
        var dictionaries = objectMapper.readValue(body, DictionaryTypeView[].class);
        assertThat(dictionaries)
                .filteredOn(d -> "FAULT_CAUSE".equals(d.code()))
                .singleElement()
                .satisfies(
                        d -> {
                            assertThat(d.moduleCode()).isEqualTo("maint");
                            assertThat(d.hierarchical()).isTrue();
                            assertThat(d.itemsEditable()).isTrue();
                            assertThat(d.items())
                                    .filteredOn(i -> i.builtin())
                                    .allSatisfy(i -> assertThat(i.parentCode()).isNull())
                                    .extracting(i -> i.code())
                                    .containsExactly(
                                            "DESIGN",
                                            "MANUFACTURE",
                                            "INSTALL",
                                            "OPERATION",
                                            "MAINTENANCE",
                                            "WEAR",
                                            "EXTERNAL");
                        });
        assertThat(dictionaries)
                .filteredOn(d -> "FAULT_MEASURE".equals(d.code()))
                .singleElement()
                .satisfies(
                        d -> {
                            assertThat(d.moduleCode()).isEqualTo("maint");
                            assertThat(d.hierarchical()).isFalse();
                            assertThat(d.itemsEditable()).isTrue();
                            assertThat(d.items()).noneMatch(i -> i.builtin());
                        });
    }

    @Test
    @WithMockUser(authorities = "sys:dict:edit")
    void renamingKeepsCodeAndBuiltInItemsCannotBeDeleted() throws Exception {
        String typeCode = "TEST_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        jdbcTemplate.update(
                "insert into sys.cfg_dict_type (code, name, module_code, hierarchical, items_editable) values (?, ?, 'test', false, true)",
                typeCode,
                typeCode);
        jdbcTemplate.update(
                "insert into sys.cfg_dict_item (type_code, code, name, sort, builtin, enabled) values (?, 'BUILTIN', '旧名称', 1, true, true)",
                typeCode);

        mockMvc.perform(
                        put(
                                        "/api/v1/config/dict-types/{typeCode}/items/{itemCode}",
                                        typeCode,
                                        "BUILTIN")
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                java.util.Map.of(
                                                        "name", "新名称", "sort", 1, "enabled", true,
                                                        "version", 0))))
                .andExpect(status().isOk());

        String savedName =
                jdbcTemplate.queryForObject(
                        "select name from sys.cfg_dict_item where type_code = ? and code = 'BUILTIN'",
                        String.class,
                        typeCode);
        assertThat(savedName).isEqualTo("新名称");

        mockMvc.perform(
                        delete(
                                        "/api/v1/config/dict-types/{typeCode}/items/{itemCode}",
                                        typeCode,
                                        "BUILTIN")
                                .with(csrf()))
                .andExpect(status().isConflict());

        var dictionaries =
                objectMapper.readTree(
                        mockMvc.perform(get("/api/v1/config/dicts"))
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsString());
        assertThat(dictionaries.toString()).contains("BUILTIN", "新名称");
    }
}
