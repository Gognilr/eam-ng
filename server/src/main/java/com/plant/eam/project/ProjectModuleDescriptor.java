package com.plant.eam.project;

import com.plant.eam.common.module.*;
import java.util.*;

@org.springframework.stereotype.Component
class ProjectModuleDescriptor implements EamModule {
    public String code() {
        return "project";
    }

    public String name() {
        return "工程项目";
    }

    public Set<String> dependsOn() {
        return Set.of(
                "asset",
                "authz",
                "org",
                "iam",
                "config",
                "rule",
                "approval",
                "lifecycle",
                "audit",
                "notify",
                "moc",
                "maint",
                "pm",
                "contractor",
                "specialty",
                "file");
    }

    public boolean toggleable() {
        return false;
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("project:project:view", code(), "项目查询", "ACTION", null, 0),
                new ModulePermissionDef("project:project:apply", code(), "立项申报", "ACTION", null, 1),
                new ModulePermissionDef(
                        "project:project:manage", code(), "项目管理", "ACTION", null, 2),
                new ModulePermissionDef(
                        "project:project:cancel", code(), "项目取消", "ACTION", null, 3),
                new ModulePermissionDef(
                        "project:progress:report", code(), "进度填报", "ACTION", null, 4),
                new ModulePermissionDef(
                        "project:change:apply", code(), "设计变更和签证", "ACTION", null, 5),
                new ModulePermissionDef("project:config:edit", code(), "配置项目类型", "ACTION", null, 6),
                new ModulePermissionDef("project:ta:manage", code(), "大修筹备和调度", "ACTION", null, 7),
                new ModulePermissionDef("project:blind:manage", code(), "盲板记录", "ACTION", null, 8),
                new ModulePermissionDef(
                        "project:pssr:manage", code(), "开车前安全审查", "ACTION", null, 9),
                new ModulePermissionDef(
                        "project:handover:manage", code(), "设备移交", "ACTION", null, 10));
    }

    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "project:project:list",
                        code(),
                        null,
                        name(),
                        "/project/projects",
                        null,
                        "project:project:view",
                        381));
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of(
                new ModuleDocTypeDef(
                        "PROJECT",
                        name(),
                        code(),
                        "project.project",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        "PROJECT",
                        List.of(),
                        "/project/projects/{id}"),
                new ModuleDocTypeDef(
                        "PRJ_CHANGE",
                        "工程变更",
                        code(),
                        "project.change_order",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        "PRJ_CHANGE",
                        List.of(),
                        "/project/changes/{id}"));
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of(
                new ModuleRuleSetTypeDef(
                        "PRJ_SCOPE_CHANGE_FLOW",
                        "范围变更",
                        "PROJECT",
                        List.of(
                                new ModuleRuleFactDef(
                                        "scope.changeKind",
                                        "增减",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "scope.changeKind",
                                        null),
                                new ModuleRuleFactDef(
                                        "scope.estCost",
                                        "估算",
                                        RuleFactType.MONEY,
                                        null,
                                        name(),
                                        "scope.estCost",
                                        null),
                                new ModuleRuleFactDef(
                                        "commanderId",
                                        "大修总指挥",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "commanderId",
                                        null)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "flowCode",
                                        "审批流程",
                                        RuleOutputType.FLOW_CODE,
                                        true,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B09 §5"),
                new ModuleRuleSetTypeDef(
                        "PRJ_FLOW",
                        "工程审批",
                        "PROJECT",
                        List.of(
                                new ModuleRuleFactDef(
                                        "project.type",
                                        "project.type",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "project.type",
                                        null),
                                new ModuleRuleFactDef(
                                        "gate",
                                        "gate",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "gate",
                                        null),
                                new ModuleRuleFactDef(
                                        "project.estInvestment",
                                        "project.estInvestment",
                                        RuleFactType.MONEY,
                                        null,
                                        name(),
                                        "project.estInvestment",
                                        null),
                                new ModuleRuleFactDef(
                                        "project.ownerOrgId",
                                        "project.ownerOrgId",
                                        RuleFactType.ORG,
                                        null,
                                        name(),
                                        "project.ownerOrgId",
                                        null),
                                new ModuleRuleFactDef(
                                        "ownerOrgId",
                                        "ownerOrgId",
                                        RuleFactType.ORG,
                                        null,
                                        name(),
                                        "ownerOrgId",
                                        null),
                                new ModuleRuleFactDef(
                                        "equipment.specialtyCode",
                                        "equipment.specialtyCode",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "equipment.specialtyCode",
                                        null)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "flowCode",
                                        "flowCode",
                                        RuleOutputType.FLOW_CODE,
                                        true,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B09 §5"),
                new ModuleRuleSetTypeDef(
                        "PRJ_CHANGE_FLOW",
                        "变更签证",
                        "PRJ_CHANGE",
                        List.of(
                                new ModuleRuleFactDef(
                                        "change.kind",
                                        "change.kind",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "change.kind",
                                        null),
                                new ModuleRuleFactDef(
                                        "change.amountDelta",
                                        "change.amountDelta",
                                        RuleFactType.MONEY,
                                        null,
                                        name(),
                                        "change.amountDelta",
                                        null),
                                new ModuleRuleFactDef(
                                        "project.type",
                                        "project.type",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "project.type",
                                        null),
                                new ModuleRuleFactDef(
                                        "managerId",
                                        "managerId",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "managerId",
                                        null)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "flowCode",
                                        "flowCode",
                                        RuleOutputType.FLOW_CODE,
                                        true,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B09 §5"));
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of();
    }

    public List<ModuleNotifyEventDef> notifyEvents() {
        return List.of(
                new ModuleNotifyEventDef(
                        "project.project.stage-changed",
                        NotifyCategory.RESULT,
                        List.of(),
                        "PROJECT",
                        false),
                new ModuleNotifyEventDef(
                        "project.critical-task.delayed",
                        NotifyCategory.RESULT,
                        List.of(),
                        "PROJECT",
                        false),
                new ModuleNotifyEventDef(
                        "project.issue.overdue",
                        NotifyCategory.RESULT,
                        List.of(),
                        "PROJECT",
                        false),
                new ModuleNotifyEventDef(
                        "project.pssr.approved",
                        NotifyCategory.RESULT,
                        List.of(),
                        "PROJECT",
                        false),
                new ModuleNotifyEventDef(
                        "project.equipment.handed-over",
                        NotifyCategory.RESULT,
                        List.of(),
                        "PROJECT",
                        false),
                new ModuleNotifyEventDef(
                        "project.milestone.delayed",
                        NotifyCategory.RESULT,
                        List.of(),
                        "PROJECT",
                        false));
    }

    public List<ModuleJobDef> jobs() {
        return List.of(new ModuleJobDef("project.milestone-check", "每天 08:00", "里程碑滞后", true));
    }

    public List<ModuleExtensionDef> extensions() {
        return List.of();
    }

    public List<ModuleSyncDatasetDef> syncDatasets() {
        return List.of();
    }

    public String degradationNote() {
        return "缺少原始依据时阻止办理";
    }
}
