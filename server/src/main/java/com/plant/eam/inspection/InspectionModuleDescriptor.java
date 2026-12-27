package com.plant.eam.inspection;

import com.plant.eam.common.module.*;

import org.springframework.stereotype.Component;

import java.util.*;

@Component
class InspectionModuleDescriptor implements EamModule {
    public String code() {
        return "inspection";
    }

    public String name() {
        return "巡检与异常";
    }

    public Set<String> dependsOn() {
        return Set.of("asset", "maint", "org", "authz", "audit", "iam", "config");
    }

    public boolean toggleable() {
        return false;
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef(
                        "inspection:std:edit", code(), "维护巡检标准及设备检查项", "ACTION", null, 0),
                new ModulePermissionDef(
                        "inspection:route:edit", code(), "维护打卡点、路线及点检对象组", "ACTION", null, 1),
                new ModulePermissionDef(
                        "inspection:nfc:bind", code(), "管理巡检标签绑定", "ACTION", null, 2));
    }

    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "inspection:std:list",
                        code(),
                        null,
                        "检查标准",
                        "/inspection/standards",
                        null,
                        "inspection:std:edit",
                        320),
                new ModuleMenuDef(
                        "inspection:route:list",
                        code(),
                        null,
                        "巡检路线",
                        "/inspection/routes",
                        null,
                        "inspection:route:edit",
                        321));
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of(
                new ModuleDocTypeDef(
                        "INSP_CHECKPOINT",
                        "巡检打卡点",
                        code(),
                        "inspection.checkpoint",
                        List.of("owner_org_id"),
                        null,
                        null,
                        null,
                        List.of(),
                        "/inspection/checkpoints/{id}"),
                new ModuleDocTypeDef(
                        "INSP_ROUTE",
                        "巡检路线",
                        code(),
                        "inspection.route",
                        List.of("owner_org_id"),
                        null,
                        null,
                        null,
                        List.of(),
                        "/inspection/routes/{id}"),
                new ModuleDocTypeDef(
                        "INSP_OBJ_GROUP",
                        "点检对象组",
                        code(),
                        "inspection.obj_group",
                        List.of("owner_org_id"),
                        null,
                        null,
                        null,
                        List.of(),
                        "/inspection/obj-groups/{id}"));
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of(
                new ModuleDictionaryTypeDef("INSP_METHOD", "检查方法", false, true, null, List.of()),
                new ModuleDictionaryTypeDef(
                        "INSP_PHENOMENON",
                        "巡检异常现象",
                        false,
                        true,
                        "extra.defaultLevel 为默认异常级别",
                        List.of()));
    }

    public List<ModuleJobDef> jobs() {
        return List.of();
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of();
    }

    public List<ModuleNotifyEventDef> notifyEvents() {
        return List.of();
    }

    public List<ModuleExtensionDef> extensions() {
        return List.of();
    }

    public List<ModuleSyncDatasetDef> syncDatasets() {
        return List.of();
    }

    public String degradationNote() {
        return "巡检模块不可关闭";
    }
}
