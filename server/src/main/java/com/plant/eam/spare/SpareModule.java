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
        return Set.of("authz", "org", "file", "audit", "iam");
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("spare:catalog:view", code(), "备件目录", "ACTION", null, 2),
                new ModulePermissionDef("spare:catalog:edit", code(), "替代与图片", "ACTION", null, 3),
                new ModulePermissionDef("spare:side:view", "spare", "查看机旁物料", "ACTION", null, 0),
                new ModulePermissionDef("spare:side:manage", "spare", "管理机旁物料", "ACTION", null, 1));
    }

    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "spare:catalog:list",
                        code(),
                        null,
                        "备件目录",
                        "/spare/items",
                        null,
                        "spare:catalog:view",
                        419));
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
