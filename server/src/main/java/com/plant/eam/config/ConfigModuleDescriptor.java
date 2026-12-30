package com.plant.eam.config;

import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleDocTypeDef;
import com.plant.eam.common.module.ModuleExtensionDef;
import com.plant.eam.common.module.ModuleJobDef;
import com.plant.eam.common.module.ModuleMenuDef;
import com.plant.eam.common.module.ModuleNotifyEventDef;
import com.plant.eam.common.module.ModulePermissionDef;
import com.plant.eam.common.module.ModuleRuleSetTypeDef;
import com.plant.eam.common.module.ModuleSyncDatasetDef;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 系统配置模块声明的管理权限点。 */
@Component
public class ConfigModuleDescriptor implements EamModule {

    @Override
    public String code() {
        return "config";
    }

    @Override
    public String name() {
        return "系统配置";
    }

    @Override
    public Set<String> dependsOn() {
        return Set.of();
    }

    @Override
    public boolean toggleable() {
        return false;
    }

    @Override
    public List<ModulePermissionDef> permissions() {
        return List.of(
                permission("sys:dict:edit", "维护字典"),
                permission("sys:config:view", "查看系统配置"),
                permission("sys:config:edit", "维护系统配置"),
                permission("sys:form:edit", "维护表单配置"),
                permission("sys:package:export", "导出配置包"),
                permission("sys:package:import", "导入配置包"));
    }

    private static ModulePermissionDef permission(String code, String name) {
        return new ModulePermissionDef(code, "config", name, "ACTION", null, 0);
    }

    @Override
    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "config:setup:wizard",
                        code(),
                        null,
                        "新厂初始化",
                        "/config/setup",
                        null,
                        "sys:package:import",
                        290));
    }

    @Override
    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of();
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
        return "系统配置模块不可关闭";
    }
}
