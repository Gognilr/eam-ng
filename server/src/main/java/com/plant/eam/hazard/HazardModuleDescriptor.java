package com.plant.eam.hazard;

import com.plant.eam.common.module.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class HazardModuleDescriptor implements EamModule {
    public String code() {
        return "hazard";
    }

    public String name() {
        return "隐患与风险";
    }

    public Set<String> dependsOn() {
        return Set.of(
                "asset",
                "inspection",
                "org",
                "authz",
                "config",
                "audit",
                "file",
                "notify",
                "rule",
                "iam",
                "lifecycle",
                "feature",
                "approval",
                "maint",
                "pm",
                "contractor");
    }

    public boolean toggleable() {
        return false;
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("hazard:hazard:view", code(), "查看隐患", "ACTION", null, 0),
                new ModulePermissionDef(
                        "hazard:hazard:report", code(), "实名上报隐患", "ACTION", null, 1),
                new ModulePermissionDef(
                        "hazard:major:confirm", code(), "重大隐患确认", "ACTION", null, 2),
                new ModulePermissionDef(
                        "hazard:major:evaluate", code(), "整改后评估", "ACTION", null, 3),
                new ModulePermissionDef("hazard:ext:edit", code(), "外部检查管理", "ACTION", null, 4),
                new ModulePermissionDef("hazard:act:view", code(), "查看评选排名", "ACTION", null, 5),
                new ModulePermissionDef("hazard:act:rate", code(), "上报评级", "ACTION", null, 6),
                new ModulePermissionDef(
                        "hazard:config:edit", code(), "重大判定条目维护", "ACTION", null, 7),
                new ModulePermissionDef("hazard:risk:view", code(), "风险查阅", "ACTION", null, 8),
                new ModulePermissionDef("hazard:risk:edit", code(), "风险维护", "ACTION", null, 9));
    }

    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "hazard:hazard:list",
                        code(),
                        null,
                        "隐患治理",
                        "/hazard/hazards",
                        null,
                        "hazard:hazard:view",
                        340),
                new ModuleMenuDef(
                        "hazard:hazard:new",
                        code(),
                        null,
                        "随手拍与我的上报",
                        "/hazard/my-reports",
                        null,
                        "hazard:hazard:report",
                        341),
                new ModuleMenuDef(
                        "hazard:risk:list",
                        code(),
                        null,
                        "风险分级与排查",
                        "/hazard/risk",
                        null,
                        "hazard:risk:view",
                        342));
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of(
                new ModuleDocTypeDef(
                        "HAZARD",
                        "隐患",
                        code(),
                        "hazard.hazard",
                        List.of("owner_org_id", "resp_org_id"),
                        null,
                        null,
                        "HAZARD",
                        List.of("PHOTO", "HAZARD_DOCUMENT"),
                        "/hazard/hazards/{id}"),
                new ModuleDocTypeDef(
                        "RISK_MAP",
                        "风险四色图",
                        code(),
                        "hazard.risk_map",
                        List.of("owner_org_id"),
                        null,
                        null,
                        null,
                        List.of("PHOTO"),
                        "/hazard/risk"));
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of(
                new ModuleDictionaryTypeDef("HAZARD_CATEGORY", "隐患类别", true, true, null, List.of()),
                new ModuleDictionaryTypeDef("ACT_LEVEL", "上报评级", false, true, null, List.of()),
                new ModuleDictionaryTypeDef(
                        "VIOLATION_BEHAVIOR", "违章行为", false, true, null, List.of()),
                new ModuleDictionaryTypeDef(
                        "HAZARD_LEVEL",
                        "隐患级别",
                        false,
                        true,
                        null,
                        List.of(
                                new ModuleDictionaryItemDef(
                                        "MAJOR", "重大隐患", null, 3, null, Map.of(), null))));
    }

    private ModuleRuleFactDef fact(String key, RuleFactType type) {
        return new ModuleRuleFactDef(key, key, type, null, name(), key, null);
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of(
                new ModuleRuleSetTypeDef(
                        "HAZARD_LEVEL_POLICY",
                        "分级整改",
                        "HAZARD",
                        List.of(
                                fact("hazard.level", RuleFactType.STRING),
                                fact("hazard.categoryCode", RuleFactType.STRING)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "deadlineDays",
                                        "期限天数",
                                        RuleOutputType.INTEGER,
                                        true,
                                        null,
                                        false,
                                        null),
                                new ModuleRuleOutputDef(
                                        "acceptor",
                                        "验收人",
                                        RuleOutputType.APPROVER_SPEC,
                                        true,
                                        null,
                                        false,
                                        null),
                                new ModuleRuleOutputDef(
                                        "needTempMeasures",
                                        "临时措施",
                                        RuleOutputType.BOOLEAN,
                                        true,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B08 §5"),
                new ModuleRuleSetTypeDef(
                        "HAZARD_MAJOR_FLOW",
                        "治理方案审批",
                        "HAZARD",
                        List.of(
                                fact("hazard.ownerOrgId", RuleFactType.ORG),
                                fact("hazard.categoryCode", RuleFactType.STRING)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "flowCode",
                                        "审批流",
                                        RuleOutputType.FLOW_CODE,
                                        true,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B08 §5"),
                new ModuleRuleSetTypeDef(
                        "HAZARD_ESCALATION",
                        "超期督办",
                        "HAZARD",
                        List.of(
                                fact("hazard.level", RuleFactType.STRING),
                                fact("hazard.overdueDays", RuleFactType.INTEGER)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "escalateTo",
                                        "接收人",
                                        RuleOutputType.APPROVER_SPEC,
                                        true,
                                        null,
                                        false,
                                        null),
                                new ModuleRuleOutputDef(
                                        "message",
                                        "提醒",
                                        RuleOutputType.TEXT,
                                        true,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.COLLECT),
                        RuleHitPolicy.COLLECT,
                        "B08 §5"),
                new ModuleRuleSetTypeDef(
                        "HAZARD_VERIFIER",
                        "隐患核实人",
                        "HAZARD",
                        List.of(
                                fact("hazard.source", RuleFactType.STRING),
                                fact("hazard.suggestedLevel", RuleFactType.STRING),
                                fact("hazard.categoryCode", RuleFactType.STRING),
                                fact("hazard.ownerOrgId", RuleFactType.ORG)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "verifier",
                                        "核实人",
                                        RuleOutputType.APPROVER_SPEC,
                                        true,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B08 §5，Q-110"),
                new ModuleRuleSetTypeDef(
                        "HAZARD_URGENT_LEVEL",
                        "紧急上报建议级别",
                        "HAZARD",
                        List.of(
                                fact("anomaly.phenomenonCode", RuleFactType.STRING),
                                fact("equipment.criticality", RuleFactType.STRING)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "suggestedLevel",
                                        "建议级别",
                                        RuleOutputType.DICT,
                                        true,
                                        "HAZARD_LEVEL",
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B08 §5"));
    }

    public List<ModuleNotifyEventDef> notifyEvents() {
        var vars =
                List.of(
                        new ModuleNotifyVariableDef(
                                "ownerOrgId",
                                RuleFactType.ORG,
                                NotifyVariableSensitivity.BUSINESS));
        return List.of(
                new ModuleNotifyEventDef(
                        "hazard.hazard.major-confirmed",
                        NotifyCategory.URGENT,
                        vars,
                        "HAZARD",
                        false),
                new ModuleNotifyEventDef(
                        "hazard.hazard.pending-accept", NotifyCategory.TODO, vars, "HAZARD", false),
                new ModuleNotifyEventDef(
                        "hazard.hazard.closed", NotifyCategory.RESULT, vars, "HAZARD", false),
                new ModuleNotifyEventDef(
                        "hazard.hazard.due-soon", NotifyCategory.DUE, vars, "HAZARD", false),
                new ModuleNotifyEventDef(
                        "hazard.hazard.overdue", NotifyCategory.WARNING, vars, "HAZARD", false),
                new ModuleNotifyEventDef(
                        "hazard.hazard.returned", NotifyCategory.TODO, vars, "HAZARD", false),
                new ModuleNotifyEventDef(
                        "hazard.act.rated", NotifyCategory.RESULT, vars, "HAZARD", false),
                new ModuleNotifyEventDef(
                        "hazard.hazard.reported", NotifyCategory.TODO, vars, "HAZARD", false),
                new ModuleNotifyEventDef(
                        "hazard.hazard.verified", NotifyCategory.TODO, vars, "HAZARD", false),
                new ModuleNotifyEventDef(
                        "hazard.hazard.rejected", NotifyCategory.WARNING, vars, "HAZARD", false));
    }

    public List<ModuleExtensionDef> extensions() {
        return List.of();
    }

    public List<ModuleJobDef> jobs() {
        return List.of(
                new ModuleJobDef("hazard.deadline-check", "0 0 * * * *", "整改提醒与升级", true),
                new ModuleJobDef("hazard.act-ranking", "0 0 2 1 * *", "评选周期归档", true));
    }

    public List<ModuleFeatureDef> subFeatures() {
        return List.of(
                new ModuleFeatureDef("hazard.act", "评选积分", "保留原账，暂停评级和新增积分"),
                new ModuleFeatureDef("hazard.risk", "风险分级管控", "暂停措施排查计划，不影响隐患治理"));
    }

    public List<ModuleSyncDatasetDef> syncDatasets() {
        return List.of(
                new ModuleSyncDatasetDef(
                        "hazard.my-tasks",
                        SyncDatasetKind.WINDOWED,
                        "本人待核实、整改和验收",
                        Set.of("hazardId", "version", "no", "status", "foundAt"),
                        Set.of("EX_PAD", "EX_PHONE")));
    }

    public String degradationNote() {
        return "隐患初报不可关闭";
    }
}
