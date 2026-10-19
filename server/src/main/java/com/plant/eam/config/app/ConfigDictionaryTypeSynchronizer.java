package com.plant.eam.config.app;

import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleDictionaryItemDef;
import com.plant.eam.common.module.ModuleDictionaryTypeDef;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** 将模块声明的字典元数据同步到 config 自有表。 */
@Component
class ConfigDictionaryTypeSynchronizer implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final List<EamModule> modules;

    ConfigDictionaryTypeSynchronizer(
            JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, List<EamModule> modules) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.modules = modules;
    }

    @Override
    public void run(ApplicationArguments args) {
        Map<String, String> declaredOwners = new HashMap<>();
        modules.stream()
                .sorted(Comparator.comparing(EamModule::code))
                .forEach(
                        module ->
                                module.dictionaryTypes().stream()
                                        .sorted(Comparator.comparing(ModuleDictionaryTypeDef::code))
                                        .forEach(
                                                type -> {
                                                    String priorOwner =
                                                            declaredOwners.putIfAbsent(
                                                                    type.code(), module.code());
                                                    if (priorOwner != null) {
                                                        throw new IllegalStateException(
                                                                "字典类型由多个模块声明：" + type.code());
                                                    }
                                                    synchronizeType(module, type);
                                                }));
    }

    private void synchronizeType(EamModule module, ModuleDictionaryTypeDef type) {
        if (type.code() == null
                || type.code().isBlank()
                || type.name() == null
                || type.name().isBlank()) {
            throw new IllegalStateException("模块声明的字典类型编码或名称无效：" + module.code());
        }
        int inserted =
                jdbcTemplate.update(
                        "insert into sys.cfg_dict_type (code, name, module_code, hierarchical, items_editable, description) values (?, ?, ?, ?, ?, ?) on conflict (code) do nothing",
                        type.code(),
                        type.name(),
                        module.code(),
                        type.hierarchical(),
                        type.itemsEditable(),
                        type.description());
        if (inserted == 0) {
            String owner =
                    jdbcTemplate.queryForObject(
                            "select module_code from sys.cfg_dict_type where code = ?",
                            String.class,
                            type.code());
            if (!module.code().equals(owner)) {
                throw new IllegalStateException("字典类型归属与模块声明不一致：" + type.code());
            }
            jdbcTemplate.update(
                    "update sys.cfg_dict_type set hierarchical = ?, items_editable = ?, description = ? where code = ? and module_code = ?",
                    type.hierarchical(),
                    type.itemsEditable(),
                    type.description(),
                    type.code(),
                    module.code());
        }
        type.builtinItems().stream()
                .sorted(Comparator.comparingInt(ModuleDictionaryItemDef::sort))
                .forEach(item -> synchronizeBuiltinItem(type, item));
    }

    private void synchronizeBuiltinItem(
            ModuleDictionaryTypeDef type, ModuleDictionaryItemDef item) {
        if (item.code() == null
                || item.code().isBlank()
                || item.name() == null
                || item.name().isBlank()) {
            throw new IllegalStateException("模块声明的内置字典项编码或名称无效：" + type.code());
        }
        jdbcTemplate.update(
                "insert into sys.cfg_dict_item (type_code, code, name, parent_code, sort, color, extra, builtin, enabled, remark) values (?, ?, ?, ?, ?, ?, ?::jsonb, true, true, ?) on conflict (type_code, code) do nothing",
                type.code(),
                item.code(),
                item.name(),
                item.parentCode(),
                item.sort(),
                item.color(),
                json(item.extra()),
                item.remark());
        Boolean builtin =
                jdbcTemplate.queryForObject(
                        "select builtin from sys.cfg_dict_item where type_code = ? and code = ?",
                        Boolean.class,
                        type.code(),
                        item.code());
        if (!Boolean.TRUE.equals(builtin)) {
            throw new IllegalStateException(
                    "模块声明的内置字典项在数据库中不是 builtin：" + type.code() + "/" + item.code());
        }
    }

    private String json(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception exception) {
            throw new IllegalStateException("内置字典项附加属性无法序列化", exception);
        }
    }
}
