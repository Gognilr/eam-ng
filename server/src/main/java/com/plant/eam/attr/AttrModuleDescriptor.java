package com.plant.eam.attr;

import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleDictionaryTypeDef;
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

@Component
class AttrModuleDescriptor implements EamModule {

    @Override
    public String code() {
        return "attr";
    }

    @Override
    public String name() {
        return "属性模板";
    }

    @Override
    public Set<String> dependsOn() {
        return Set.of("config");
    }

    @Override
    public boolean toggleable() {
        return false;
    }

    @Override
    public List<ModulePermissionDef> permissions() {
        return List.of(
                permission("sys:attr:view", "查看属性模板"),
                permission("sys:attr:edit", "维护属性模板"),
                permission("sys:attr:publish", "发布属性模板"));
    }

    private static ModulePermissionDef permission(String code, String name) {
        return new ModulePermissionDef(code, "attr", name, "ACTION", null, 0);
    }

    @Override
    public List<ModuleMenuDef> menus() {
        return List.of();
    }

    @Override
    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of();
    }

    @Override
    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of(
                new ModuleDictionaryTypeDef(
                        "UNIT", "计量单位", false, true, "属性模板字段使用的计量单位编码；由系统配置维护，不预置单位项。", List.of()));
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
        return "属性模块不可关闭。";
    }
}
