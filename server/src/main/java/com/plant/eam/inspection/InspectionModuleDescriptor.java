package com.plant.eam.inspection;

import com.plant.eam.common.module.*;
import com.plant.eam.inspection.app.InspectionDatasets;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class InspectionModuleDescriptor implements EamModule {
    // hardcode-ok: TEAM 既有字典层级及规则事实的显示名称，实际执行组织来自任务。
    private static final String TEAM_LABEL = "班组";

    public String code() {
        return "inspection";
    }

    public String name() {
        return "巡检与异常";
    }

    public Set<String> dependsOn() {
        return Set.of(
                "asset",
                "maint",
                "org",
                "authz",
                "audit",
                "iam",
                "config",
                "schedule",
                "file",
                "notify",
                "rule",
                "lifecycle");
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
                        "inspection:nfc:bind", code(), "管理巡检标签绑定", "ACTION", null, 2),
                new ModulePermissionDef(
                        "inspection:plan:edit", code(), "维护巡检计划和排程", "ACTION", null, 3),
                new ModulePermissionDef(
                        "inspection:task:view", code(), "查看巡检任务", "ACTION", null, 4),
                new ModulePermissionDef(
                        "inspection:task:execute", code(), "现场执行巡检", "ACTION", null, 5),
                new ModulePermissionDef(
                        "inspection:record:view", code(), "查看巡检记录与趋势", "ACTION", null, 6),
                new ModulePermissionDef(
                        "inspection:penalty:view", code(), "查看巡检考核记录", "ACTION", null, 7),
                new ModulePermissionDef(
                        "inspection:anomaly:view", code(), "查看巡检异常", "ACTION", null, 8),
                new ModulePermissionDef(
                        "inspection:anomaly:report", code(), "上报巡检异常", "ACTION", null, 9),
                new ModulePermissionDef(
                        "inspection:anomaly:handle", code(), "处置巡检异常", "ACTION", null, 10),
                new ModulePermissionDef(
                        "inspection:special:edit", code(), "维护专项模板", "ACTION", null, 11),
                new ModulePermissionDef(
                        "inspection:special:issue", code(), "下发和汇总专项检查", "ACTION", null, 12),
                new ModulePermissionDef(
                        "inspection:care:edit", code(), "维护特护机组和小组", "ACTION", null, 13),
                new ModulePermissionDef(
                        "inspection:care:record", code(), "登记特护参数和联合检查", "ACTION", null, 14),
                new ModulePermissionDef(
                        "inspection:special:view", code(), "查看专项进度", "ACTION", null, 15));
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
                        321),
                new ModuleMenuDef(
                        "inspection:plan:list",
                        code(),
                        null,
                        "巡检计划",
                        "/inspection/plans",
                        null,
                        "inspection:plan:edit",
                        322),
                new ModuleMenuDef(
                        "inspection:task:list",
                        code(),
                        null,
                        "巡检任务",
                        "/inspection/tasks",
                        null,
                        "inspection:task:view",
                        323),
                new ModuleMenuDef(
                        "inspection:record:list",
                        code(),
                        null,
                        "巡检记录",
                        "/inspection/records",
                        null,
                        "inspection:record:view",
                        324),
                new ModuleMenuDef(
                        "inspection:anomaly:list",
                        code(),
                        null,
                        "异常处置",
                        "/inspection/anomalies",
                        null,
                        "inspection:anomaly:view",
                        325),
                new ModuleMenuDef(
                        "inspection:anomaly:new",
                        code(),
                        null,
                        "异常上报",
                        "/inspection/anomalies/new",
                        null,
                        "inspection:anomaly:report",
                        326),
                new ModuleMenuDef(
                        "inspection:special:list",
                        code(),
                        null,
                        "专项检查",
                        "/inspection/special",
                        null,
                        "inspection:special:issue",
                        327),
                new ModuleMenuDef(
                        "inspection:special:templates",
                        code(),
                        null,
                        "专项模板",
                        "/inspection/templates",
                        null,
                        "inspection:special:edit",
                        328),
                new ModuleMenuDef(
                        "inspection:care:list",
                        code(),
                        null,
                        "特护档案",
                        "/inspection/care",
                        null,
                        "inspection:care:record",
                        329),
                new ModuleMenuDef(
                        "inspection:care:units",
                        code(),
                        null,
                        "特护小组",
                        "/inspection/care-units",
                        null,
                        "inspection:care:edit",
                        330),
                new ModuleMenuDef(
                        "inspection:special:assigned",
                        code(),
                        null,
                        "本单位专项",
                        "/inspection/assigned",
                        null,
                        "inspection:task:execute",
                        331),
                new ModuleMenuDef(
                        "inspection:special:progress",
                        code(),
                        null,
                        "专项进度",
                        "/inspection/special-progress",
                        null,
                        "inspection:special:view",
                        332));
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of(
                new ModuleDocTypeDef(
                        "SPECIAL_CHECK",
                        "专项子任务",
                        code(),
                        "inspection.special_subtask",
                        List.of("org_id"),
                        null,
                        null,
                        null,
                        List.of("PHOTO"),
                        "/inspection/special/{id}"),
                new ModuleDocTypeDef(
                        "INSP_CARE",
                        "特护机组",
                        code(),
                        "inspection.care_unit",
                        List.of("owner_org_id"),
                        null,
                        null,
                        null,
                        List.of("PHOTO"),
                        "/inspection/care/{id}"),
                new ModuleDocTypeDef(
                        "INSP_ANOMALY",
                        "巡检异常",
                        code(),
                        "inspection.anomaly",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        "INSP_ANOMALY",
                        List.of("PHOTO"),
                        "/inspection/anomalies/{id}"),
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
                        "/inspection/obj-groups/{id}"),
                new ModuleDocTypeDef(
                        "INSP_PLAN",
                        "巡检计划",
                        code(),
                        "inspection.plan",
                        List.of("owner_org_id"),
                        null,
                        null,
                        null,
                        List.of(),
                        "/inspection/plans/{id}"));
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of(
                new ModuleDictionaryTypeDef("INSP_METHOD", "检查方法", false, true, null, List.of()),
                new ModuleDictionaryTypeDef(
                        "INSP_PENALTY_TARGET",
                        "巡检扣分对象",
                        false,
                        false,
                        null,
                        List.of(
                                new ModuleDictionaryItemDef(
                                        "TEAM", TEAM_LABEL, null, 1, null, Map.of(), null),
                                new ModuleDictionaryItemDef(
                                        "PERSON", "个人", null, 2, null, Map.of(), null),
                                new ModuleDictionaryItemDef(
                                        "BOTH",
                                        TEAM_LABEL + "和个人",
                                        null,
                                        3,
                                        null,
                                        Map.of(),
                                        null))),
                new ModuleDictionaryTypeDef(
                        "INSP_PHENOMENON",
                        "巡检异常现象",
                        false,
                        true,
                        "extra.defaultLevel 为默认异常级别",
                        List.of()));
    }

    public List<ModuleJobDef> jobs() {
        return List.of(
                new ModuleJobDef("inspection.special-overdue", "每天 08:00", "专项检查逾期提醒", true),
                new ModuleJobDef("inspection.task-generate", "每小时", "按计划生成未来 24 小时的巡检任务", true),
                new ModuleJobDef("inspection.task-miss-check", "每五分钟", "巡检窗口漏检判定及考核", true),
                new ModuleJobDef("inspection.anomaly-deadline", "每五分钟", "巡检异常处置超时", true),
                new ModuleJobDef("inspection.observe-due", "每小时", "观察到期提醒", true));
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of(
                new ModuleRuleSetTypeDef(
                        "INSP_ANOMALY_POLICY",
                        "异常处置策略",
                        "INSP_ANOMALY",
                        List.of(
                                new ModuleRuleFactDef(
                                        "anomaly.level",
                                        "级别",
                                        RuleFactType.STRING,
                                        null,
                                        "异常",
                                        null,
                                        null),
                                new ModuleRuleFactDef(
                                        "anomaly.source",
                                        "来源",
                                        RuleFactType.STRING,
                                        null,
                                        "异常",
                                        null,
                                        null),
                                new ModuleRuleFactDef(
                                        "anomaly.ownerOrgId",
                                        "属地",
                                        RuleFactType.ORG,
                                        null,
                                        "异常",
                                        null,
                                        null),
                                new ModuleRuleFactDef(
                                        "equipment.criticality",
                                        "关键程度",
                                        RuleFactType.STRING,
                                        null,
                                        "设备",
                                        null,
                                        null),
                                new ModuleRuleFactDef(
                                        "equipment.specialtyCode",
                                        "专业",
                                        RuleFactType.STRING,
                                        null,
                                        "设备",
                                        null,
                                        null),
                                new ModuleRuleFactDef(
                                        "equipment.classId",
                                        "子类",
                                        RuleFactType.CLASS,
                                        null,
                                        "设备",
                                        null,
                                        null),
                                new ModuleRuleFactDef(
                                        "item.type",
                                        "检查项类型",
                                        RuleFactType.STRING,
                                        null,
                                        "检查项",
                                        null,
                                        null)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "autoRepairDraft",
                                        "自动报修草稿",
                                        RuleOutputType.BOOLEAN,
                                        true,
                                        null,
                                        false,
                                        null),
                                new ModuleRuleOutputDef(
                                        "handleDeadlineMin",
                                        "处置时限",
                                        RuleOutputType.DURATION_MIN,
                                        false,
                                        null,
                                        false,
                                        null),
                                new ModuleRuleOutputDef(
                                        "requirePhoto",
                                        "需要照片",
                                        RuleOutputType.BOOLEAN,
                                        true,
                                        null,
                                        false,
                                        null),
                                new ModuleRuleOutputDef(
                                        "defaultPriority",
                                        "报修优先级",
                                        RuleOutputType.DICT,
                                        false,
                                        "WO_PRIORITY",
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B03 §5"),
                new ModuleRuleSetTypeDef(
                        "INSP_PENALTY",
                        "漏检考核扣分",
                        "INSP_TASK",
                        List.of(
                                new ModuleRuleFactDef(
                                        "task.layer",
                                        "巡检层次",
                                        RuleFactType.STRING,
                                        null,
                                        "任务",
                                        null,
                                        null),
                                new ModuleRuleFactDef(
                                        "task.execOrgId",
                                        "执行" + TEAM_LABEL,
                                        RuleFactType.ORG,
                                        null,
                                        "任务",
                                        null,
                                        null),
                                new ModuleRuleFactDef(
                                        "missed.kind",
                                        "缺失类型",
                                        RuleFactType.STRING,
                                        null,
                                        "漏检",
                                        null,
                                        null)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "points",
                                        "扣分",
                                        RuleOutputType.NUMBER,
                                        true,
                                        null,
                                        false,
                                        null),
                                new ModuleRuleOutputDef(
                                        "target",
                                        "扣分对象",
                                        RuleOutputType.DICT,
                                        true,
                                        "INSP_PENALTY_TARGET",
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B03 §5"));
    }

    public List<ModuleNotifyEventDef> notifyEvents() {
        var owner =
                new ModuleNotifyVariableDef(
                        "ownerOrgId", RuleFactType.ORG, NotifyVariableSensitivity.BUSINESS);
        var fields =
                List.of(
                        owner,
                        new ModuleNotifyVariableDef(
                                "level", RuleFactType.STRING, NotifyVariableSensitivity.BUSINESS));
        return List.of(
                new ModuleNotifyEventDef(
                        "inspection.anomaly.raised",
                        NotifyCategory.WARNING,
                        fields,
                        "INSP_ANOMALY",
                        false),
                new ModuleNotifyEventDef(
                        "inspection.anomaly.urgent-reported",
                        NotifyCategory.URGENT,
                        fields,
                        "INSP_ANOMALY",
                        false),
                new ModuleNotifyEventDef(
                        "inspection.anomaly.overdue",
                        NotifyCategory.WARNING,
                        fields,
                        "INSP_ANOMALY",
                        false),
                new ModuleNotifyEventDef(
                        "inspection.anomaly.observe-due",
                        NotifyCategory.DUE,
                        List.of(
                                owner,
                                fields.getLast(),
                                new ModuleNotifyVariableDef(
                                        "dueDate",
                                        RuleFactType.DATE,
                                        NotifyVariableSensitivity.BUSINESS)),
                        "INSP_ANOMALY",
                        true),
                new ModuleNotifyEventDef(
                        "inspection.anomaly.repair-draft",
                        NotifyCategory.TODO,
                        fields,
                        "INSP_ANOMALY",
                        false),
                new ModuleNotifyEventDef(
                        "inspection.nfc.abnormal",
                        NotifyCategory.WARNING,
                        List.of(owner),
                        "INSP_CHECKPOINT",
                        false),
                new ModuleNotifyEventDef(
                        "inspection.special.issued",
                        NotifyCategory.TODO,
                        List.of(owner),
                        "SPECIAL_CHECK",
                        false),
                new ModuleNotifyEventDef(
                        "inspection.special.overdue",
                        NotifyCategory.WARNING,
                        List.of(owner),
                        "SPECIAL_CHECK",
                        false),
                new ModuleNotifyEventDef(
                        "inspection.task.missed",
                        NotifyCategory.WARNING,
                        List.of(owner),
                        "INSP_TASK",
                        false));
    }

    public List<ModuleExtensionDef> extensions() {
        return List.of();
    }

    public List<ModuleSyncDatasetDef> syncDatasets() {
        return InspectionDatasets.DEFINITIONS;
    }

    public String degradationNote() {
        return "巡检模块不可关闭";
    }
}
