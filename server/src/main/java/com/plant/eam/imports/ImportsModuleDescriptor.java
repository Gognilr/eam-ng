package com.plant.eam.imports;

import com.plant.eam.common.module.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class ImportsModuleDescriptor implements EamModule {
    public String code() {
        return "imports";
    }

    public String name() {
        return "导入中心"; // hardcode-ok: P3 4 功能名称，不是组织名称
    }

    public Set<String> dependsOn() {
        return Set.of("file", "attr", "config", "authz", "audit", "feature");
    }

    public boolean toggleable() {
        return false;
    }

    public List<ModulePermissionDef> permissions() {
        return List.of();
    }

    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "imports:jobs:list", code(), null, "导入任务", "/imports", null, null, 230));
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of();
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of();
    }

    public List<ModuleNotifyEventDef> notifyEvents() {
        return List.of();
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of();
    }

    public List<ModuleJobDef> jobs() {
        return List.of();
    }

    public List<ModuleExtensionDef> extensions() {
        return List.of();
    }

    public List<ModuleSyncDatasetDef> syncDatasets() {
        return List.of();
    }

    public String degradationNote() {
        return "导入中心不能关闭；具体定义权限由所属模块控制"; // hardcode-ok: P3 4 功能名称
    }
}
