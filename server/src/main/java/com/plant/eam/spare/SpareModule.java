package com.plant.eam.spare;

import com.plant.eam.common.module.*;
import java.util.*;

@org.springframework.stereotype.Component
class SpareModule implements EamModule {
    public String code() {
        return "spare";
    }

    public String name() {
        return "备件与机旁物料";
    }

    public boolean toggleable() {
        return false;
    }

    public Set<String> dependsOn() {
        return Set.of("authz", "org");
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("spare:side:view", "spare", "查看机旁物料", "ACTION", null, 0),
                new ModulePermissionDef("spare:side:manage", "spare", "管理机旁物料", "ACTION", null, 1));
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
        return "机旁库存不合并外部余额，缺少凭据不扣减。";
    }
}
