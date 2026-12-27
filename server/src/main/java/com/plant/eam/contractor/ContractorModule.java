package com.plant.eam.contractor;

import com.plant.eam.common.module.*;
import java.util.*;

@org.springframework.stereotype.Component
class ContractorModule implements EamModule {
    public String code() {
        return "contractor";
    }

    public String name() {
        return "外来人员与入厂";
    }

    public boolean toggleable() {
        return false;
    }

    public Set<String> dependsOn() {
        return Set.of("authz", "org");
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("contractor:company:view", "contractor", "查看单位名录", "ACTION", null, 0));
    }

    public List<ModuleMenuDef> menus() {
        return List.of();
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
        return "仅提供有效名录，不代办接单。";
    }
}
