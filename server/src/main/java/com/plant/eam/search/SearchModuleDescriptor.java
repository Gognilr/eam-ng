package com.plant.eam.search;

import com.plant.eam.common.module.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class SearchModuleDescriptor implements EamModule {
    public String code() {
        return "search";
    }

    public String name() {
        return "全文检索";
    }

    public Set<String> dependsOn() {
        return Set.of("lifecycle", "authz", "file", "config", "audit");
    }

    public boolean toggleable() {
        return false;
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("sys:search:admin", "search", "重建检索索引", "ACTION", null, 0));
    }

    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "search:query", code(), null, "全文检索", "/search", null, null, 250));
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
        return "缺失或重复来源提供方时拒绝检索该来源；索引不替代业务权限";
    }
}
