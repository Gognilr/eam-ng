package com.plant.eam.config.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
