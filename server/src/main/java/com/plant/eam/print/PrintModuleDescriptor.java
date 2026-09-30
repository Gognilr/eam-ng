package com.plant.eam.print;

import com.plant.eam.common.module.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class PrintModuleDescriptor implements EamModule {
    public String code() {
        return "print";
    }

    public String name() {
        return "打印";
    }

    public Set<String> dependsOn() {
        return Set.of("file", "lifecycle", "config", "authz", "audit");
    }

    public boolean toggleable() {
        return false;
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("sys:print:edit", "print", "维护打印模板", "ACTION", null, 0));
    }

    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "print:templates:list",
                        code(),
                        null,
                        "打印模板",
                        "/print/templates",
                        null,
                        "sys:print:edit",
                        240));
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
        return "打印框架不能关闭；缺失业务模型提供方时拒绝渲染";
    }
}
