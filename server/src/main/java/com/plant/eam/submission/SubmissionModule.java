package com.plant.eam.submission;

import com.plant.eam.common.module.*;
import java.util.*;

@org.springframework.stereotype.Component
class SubmissionModule implements EamModule {
    public String code() {
        return "submission";
    }

    public String name() {
        return "数据上报";
    }

    public Set<String> dependsOn() {
        return Set.of("iam", "authz", "audit", "org", "config", "feature", "hazard", "report");
    }

    public boolean toggleable() {
        return true;
    }

    public String degradationNote() {
        return "仅本机模拟，停用保留水位和回执";
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef(
                        "submission:config:edit", code(), "通道与映射", "ACTION", null, 0),
                new ModulePermissionDef(
                        "submission:log:view", code(), "查看批次回执", "ACTION", null, 1));
    }

    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "submission:log:list",
                        code(),
                        null,
                        name(),
                        "/submission",
                        null,
                        "submission:log:view",
                        450));
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of();
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of();
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of();
    }

    public List<ModuleNotifyEventDef> notifyEvents() {
        return List.of();
    }

    public List<ModuleJobDef> jobs() {
        return List.of(new ModuleJobDef("submission.due", "每分钟", "按映射或重试时间执行厂内模拟", true));
    }

    public List<ModuleExtensionDef> extensions() {
        return List.of();
    }

    public List<ModuleSyncDatasetDef> syncDatasets() {
        return List.of();
    }
}
