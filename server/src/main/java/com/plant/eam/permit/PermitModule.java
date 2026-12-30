package com.plant.eam.permit;

import com.plant.eam.common.module.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class PermitModule implements EamModule {
    public String code() {
        return "permit";
    }

    public String name() {
        return "作业许可";
    }

    public boolean toggleable() {
        return true;
    }

    public Set<String> dependsOn() {
        return Set.of(
                "maint",
                "asset",
                "specialty",
                "iam",
                "authz",
                "org",
                "contractor",
                "config",
                "feature",
                "audit",
                "file",
                "notify",
                "schedule");
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("permit:permit:view", code(), "票面与历史", "ACTION", null, 0),
                new ModulePermissionDef("permit:permit:apply", code(), "编制申请", "ACTION", null, 1),
                new ModulePermissionDef("permit:permit:stop", code(), "叫停", "ACTION", null, 2),
                new ModulePermissionDef("permit:permit:patrol", code(), "巡查", "ACTION", null, 3),
                new ModulePermissionDef("permit:day:handover", code(), "当班办理", "ACTION", null, 4),
                new ModulePermissionDef("permit:gas:test", code(), "气体检测", "ACTION", null, 5),
                new ModulePermissionDef(
                        "permit:isolation:execute", code(), "隔离执行", "ACTION", null, 6),
                new ModulePermissionDef("permit:jha:edit", code(), "现场危害分析", "ACTION", null, 7),
                new ModulePermissionDef("permit:isoplan:edit", code(), "隔离方案", "ACTION", null, 8),
                new ModulePermissionDef("permit:elec:edit", code(), "电气两票", "ACTION", null, 9),
                new ModulePermissionDef("permit:elec:execute", code(), "电气作业", "ACTION", null, 10),
                new ModulePermissionDef("permit:valve:edit", code(), "阀门强制", "ACTION", null, 11),
                new ModulePermissionDef("permit:config:edit", code(), "措施和风险库", "ACTION", null, 12),
                new ModulePermissionDef("permit:stats:view", code(), "当日作业", "ACTION", null, 13),
                new ModulePermissionDef(
                        "permit:permit:external", code(), "外部核实", "ACTION", null, 14));
    }

    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "permit:permit:list",
                        code(),
                        null,
                        name(),
                        "/permits",
                        null,
                        "permit:permit:view",
                        420));
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of(
                new ModuleDocTypeDef(
                        "PERMIT",
                        name(),
                        code(),
                        "permit.permit",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of("SIGNATURE", "SIGNATURE_DATA"),
                        "/permits/{id}"));
    }

    public List<ModuleNotifyEventDef> notifyEvents() {
        return List.of(
                new ModuleNotifyEventDef(
                        "permit.permit.suspended",
                        NotifyCategory.URGENT,
                        List.of(),
                        "PERMIT",
                        false),
                new ModuleNotifyEventDef(
                        "permit.ticket.expired",
                        NotifyCategory.URGENT,
                        List.of(),
                        "PERMIT",
                        false));
    }

    public List<ModuleJobDef> jobs() {
        return List.of(new ModuleJobDef("permit.expire", "每分钟", "许可有效期、在岗与检测", true));
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of();
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of();
    }

    public List<ModuleExtensionDef> extensions() {
        return List.of();
    }

    public List<ModuleSyncDatasetDef> syncDatasets() {
        return List.of();
    }

    public String degradationNote() {
        return "逐票核实外部原件，保留历史和在办清单";
    }
}
