package com.plant.eam.ops;

import com.plant.eam.common.module.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
public class OpsModuleDescriptor implements EamModule {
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
                permission("ops:device:manage", "管理移动终端"),
                permission("ops:maintenance:manage", "发布维护公告并控制维护闸门"),
                permission("ops:maintenance:min-app-version", "维护期间提高最低 App 版本"),
                permission("ops:migration:view", "查看数据库迁移验收状态"));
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
                        "ops.backup.overdue", NotifyCategory.WARNING, List.of(), null, false),
                new ModuleNotifyEventDef(
                        "ops.health.failed", NotifyCategory.WARNING, List.of(), null, false),
                new ModuleNotifyEventDef(
                        "ops.storage.warning", NotifyCategory.WARNING, List.of(), null, false),
                new ModuleNotifyEventDef(
                        "ops.certificate.warning", NotifyCategory.WARNING, List.of(), null, false),
                new ModuleNotifyEventDef(
                        "ops.time.warning", NotifyCategory.WARNING, List.of(), null, false),
                new ModuleNotifyEventDef(
                        "ops.nas.warning", NotifyCategory.WARNING, List.of(), null, false),
                new ModuleNotifyEventDef(
                        "ops.host.warning", NotifyCategory.WARNING, List.of(), null, false));
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of();
    }

    public List<ModuleJobDef> jobs() {
        return List.of(
                new ModuleJobDef(
                        "ops.backup-status-scan", "每 10 分钟", "读取专用备份状态目录并检查数据库成功备份时限", true),
                new ModuleJobDef("ops.health-status-scan", "每 5 分钟", "读取可信本机健康状态并投递站内告警", true),
                new ModuleJobDef("ops.storage-capacity-scan", "每小时", "通过文件模块采样配置卷并检查容量告警", true),
                new ModuleJobDef("ops.certificate-expiry-scan", "每天", "检查实际服务器和中间CA公有有效期并告警", true),
                new ModuleJobDef("ops.time-offset-scan", "每 5 分钟", "只读检查本机厂内NTP偏差与测量质量", true),
                new ModuleJobDef("ops.nas-capacity-scan", "每 5 分钟", "只读当前机NAS保护状态并投递周期告警", true),
                new ModuleJobDef(
                        "ops.remote-host-scan", "每 5 分钟", "只读可信备用与DMZ主机安全状态并投递周期告警", true));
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
