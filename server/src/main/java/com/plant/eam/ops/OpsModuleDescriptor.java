package com.plant.eam.ops;

import com.plant.eam.common.module.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class OpsModuleDescriptor implements EamModule {
    public String code() {
        return "ops";
    }

    public String name() {
        return "运维控制台";
    }

    public Set<String> dependsOn() {
        return Set.of(
                "config",
                "authz",
                "audit",
                "notify",
                "file",
                "schedule",
                "integration",
                "feature",
                "iam",
                "org",
                "print",
                "search",
                "imports");
    }

    public boolean toggleable() {
        return false;
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                permission("ops:health:view", "查看系统健康"),
                permission("ops:backup:view", "查看备份状态"),
                permission("ops:usage:view", "查看使用情况"),
                permission("ops:feedback:handle", "处理问题反馈"),
                permission("ops:device:manage", "管理移动终端"));
    }

    private ModulePermissionDef permission(String code, String name) {
        return new ModulePermissionDef(code, "ops", name, "ACTION", null, 0);
    }

    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef("ops:console", code(), null, "运维与反馈", "/ops", null, null, 260));
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of();
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of();
    }

    public List<ModuleNotifyEventDef> notifyEvents() {
        return List.of(
                new ModuleNotifyEventDef(
                        "ops.backup.overdue", NotifyCategory.WARNING, List.of(), null, false));
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of();
    }

    public List<ModuleJobDef> jobs() {
        return List.of(
                new ModuleJobDef(
                        "ops.backup-status-scan", "每 10 分钟", "读取专用备份状态目录并检查数据库成功备份时限", true));
    }

    public List<ModuleExtensionDef> extensions() {
        return List.of();
    }

    public List<ModuleSyncDatasetDef> syncDatasets() {
        return List.of();
    }

    public String degradationNote() {
        return "运维平台不能关闭；缺失业务统计提供方时不伪报零值";
    }
}
