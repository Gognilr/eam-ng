package com.plant.eam.pm;

import com.plant.eam.common.module.*;
import java.util.*;

@org.springframework.stereotype.Component
class PmModule implements EamModule {
    public String code() {
        return "pm";
    }

    public String name() {
        return "预防维护";
    }

    public boolean toggleable() {
        return false;
    }

    public Set<String> dependsOn() {
        return Set.of(
                "iam",
                "authz",
                "org",
                "asset",
                "approval",
                "rule",
                "notify",
                "audit",
                "config",
                "maint",
                "schedule",
                "knowledge",
                "inspection",
                "spare",
                "search",
                "file");
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("pm:forecast:view", code(), "查看状态预测", "ACTION", null, 15),
                new ModulePermissionDef("pm:forecast:handle", code(), "处理状态预测", "ACTION", null, 16),
                new ModulePermissionDef("pm:proc:view", code(), "查看规程", "ACTION", null, 0),
                new ModulePermissionDef("pm:proc:edit", code(), "编写规程", "ACTION", null, 1),
                new ModulePermissionDef("pm:proc:publish", code(), "发布规程", "ACTION", null, 2),
                new ModulePermissionDef("pm:std:view", code(), "查看标准", "ACTION", null, 3),
                new ModulePermissionDef("pm:std:edit", code(), "编制标准", "ACTION", null, 4),
                new ModulePermissionDef("pm:due:view", code(), "查看到期", "ACTION", null, 5),
                new ModulePermissionDef("pm:due:generate", code(), "生成工单", "ACTION", null, 6),
                new ModulePermissionDef("pm:deferral:apply", code(), "维护延期", "ACTION", null, 7),
                new ModulePermissionDef("pm:backlog:view", code(), "停机待办", "ACTION", null, 8),
                new ModulePermissionDef("pm:backlog:edit", code(), "办理待办", "ACTION", null, 9),
                new ModulePermissionDef("pm:plan:view", code(), "查看计划", "ACTION", null, 10),
                new ModulePermissionDef("pm:plan:compile", code(), "编排计划", "ACTION", null, 11),
                new ModulePermissionDef("pm:lube:view", code(), "查看润滑", "ACTION", null, 12),
                new ModulePermissionDef("pm:lube:edit", code(), "维护五定", "ACTION", null, 13),
                new ModulePermissionDef("pm:lube:execute", code(), "执行润滑", "ACTION", null, 14));
    }

    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef("pm:due:list", code(), null, "计划与规程", "/pm", null, null, 380));
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of(
                new ModuleDocTypeDef(
                        "PM_FORECAST",
                        "状态预测",
                        code(),
                        "pm.condition_forecast",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/pm/forecasts/{id}"),
                new ModuleDocTypeDef(
                        "PM_BACKLOG",
                        "维护 · BACKLOG",
                        code(),
                        "pm.backlog_item",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/pm/backlog/{id}"),
                new ModuleDocTypeDef(
                        "MAINT_PLAN",
                        "维护 · PLAN",
                        code(),
                        "pm.maint_plan",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/pm/plan/{id}"),
                new ModuleDocTypeDef(
                        "PLAN_CHANGE",
                        "维护 · PLAN_CHANGE",
                        code(),
                        "pm.plan_change",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/pm/plan_change/{id}"),
                new ModuleDocTypeDef(
                        "PROC",
                        "维护 · PROC",
                        code(),
                        "pm.procedure_version",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/pm/proc/{id}"),
                new ModuleDocTypeDef(
                        "PM_DEFERRAL",
                        "维护 · PM_DEFERRAL",
                        code(),
                        "pm.deferral",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/pm/pm_deferral/{id}"),
                new ModuleDocTypeDef(
                        "PM_APPLICATION",
                        "维护 · APPLICATION",
                        code(),
                        "pm.pm_assignment",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/pm/application/{id}"),
                new ModuleDocTypeDef(
                        "PM_ITEM",
                        "维护 · ITEM",
                        code(),
                        "pm.plan_item",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/pm/item/{id}"),
                new ModuleDocTypeDef(
                        "PM_STANDARD",
                        "维护 · STANDARD",
                        code(),
                        "pm.pm_standard",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/pm/standard/{id}"),
                new ModuleDocTypeDef(
                        "PM_DUE",
                        "维护 · DUE",
                        code(),
                        "pm.due",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/pm/due/{id}"),
                new ModuleDocTypeDef(
                        "PM_POINT",
                        "维护 · POINT",
                        code(),
                        "pm.lube_point",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/pm/point/{id}"),
                new ModuleDocTypeDef(
                        "PM_OIL",
                        "维护 · OIL",
                        code(),
                        "pm.oil_product",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/pm/oil/{id}"),
                new ModuleDocTypeDef(
                        "PM_RECORD",
                        "维护 · RECORD",
                        code(),
                        "pm.lube_record",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/pm/record/{id}"),
                new ModuleDocTypeDef(
                        "PM_CAPACITY",
                        "维护 · CAPACITY",
                        code(),
                        "pm.exec_capacity",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/pm/capacity/{id}"));
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of(
                new ModuleRuleSetTypeDef(
                        "PM_DEFER_FLOW",
                        "PM_DEFER_FLOW",
                        "PM_DEFERRAL",
                        List.of(
                                new ModuleRuleFactDef(
                                        "deferral.kind",
                                        "deferral.kind",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "deferral.kind",
                                        null),
                                new ModuleRuleFactDef(
                                        "equipment.criticality",
                                        "equipment.criticality",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "equipment.criticality",
                                        null),
                                new ModuleRuleFactDef(
                                        "standard.statutory",
                                        "standard.statutory",
                                        RuleFactType.BOOLEAN,
                                        null,
                                        name(),
                                        "standard.statutory",
                                        null),
                                new ModuleRuleFactDef(
                                        "equipment.specialtyCode",
                                        "equipment.specialtyCode",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "equipment.specialtyCode",
                                        null),
                                new ModuleRuleFactDef(
                                        "deferral.days",
                                        "deferral.days",
                                        RuleFactType.INTEGER,
                                        null,
                                        name(),
                                        "deferral.days",
                                        null)),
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
                        "B05 §5"),
                new ModuleRuleSetTypeDef(
                        "PM_PROC_FLOW",
                        "PM_PROC_FLOW",
                        "PROC",
                        List.of(
                                new ModuleRuleFactDef(
                                        "procedure.specialtyCode",
                                        "procedure.specialtyCode",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "procedure.specialtyCode",
                                        null),
                                new ModuleRuleFactDef(
                                        "version.isFirst",
                                        "version.isFirst",
                                        RuleFactType.BOOLEAN,
                                        null,
                                        name(),
                                        "version.isFirst",
                                        null)),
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
                        "B05 §5"),
                new ModuleRuleSetTypeDef(
                        "PM_PLAN_FLOW",
                        "PM_PLAN_FLOW",
                        "MAINT_PLAN",
                        List.of(
                                new ModuleRuleFactDef(
                                        "plan.type",
                                        "plan.type",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "plan.type",
                                        null),
                                new ModuleRuleFactDef(
                                        "plan.estCostTotal",
                                        "plan.estCostTotal",
                                        RuleFactType.MONEY,
                                        null,
                                        name(),
                                        "plan.estCostTotal",
                                        null)),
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
                        "B05 §5"),
                new ModuleRuleSetTypeDef(
                        "PM_PLAN_CHANGE_FLOW",
                        "PM_PLAN_CHANGE_FLOW",
                        "PLAN_CHANGE",
                        List.of(
                                new ModuleRuleFactDef(
                                        "change.type",
                                        "change.type",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "change.type",
                                        null),
                                new ModuleRuleFactDef(
                                        "item.maintLevel",
                                        "item.maintLevel",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "item.maintLevel",
                                        null)),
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
                        "B05 §5"));
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of(
                new ModuleDictionaryTypeDef(
                        "PM_DEFER_REASON",
                        "延期原因",
                        false,
                        true,
                        null,
                        List.of(
                                new ModuleDictionaryItemDef(
                                        "PRODUCTION", "生产不允许停机", null, 0, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "SPARE", "备件未到", null, 1, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "RESOURCE", "人力不足", null, 2, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "CONDITION_OK", "状态监测良好", null, 3, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "OTHER", "其他", null, 4, null, null, null))),
                new ModuleDictionaryTypeDef(
                        "OIL_CATEGORY",
                        "润滑油类别",
                        false,
                        true,
                        null,
                        List.of(
                                new ModuleDictionaryItemDef(
                                        "LUBE_OIL", "润滑油", null, 0, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "GREASE", "润滑脂", null, 1, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "HYDRAULIC", "液压油", null, 2, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "TURBINE", "透平油", null, 3, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "GEAR", "齿轮油", null, 4, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "COMPRESSOR", "压缩机油", null, 5, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "TRANSFORMER", "变压器油", null, 6, null, null, null))),
                new ModuleDictionaryTypeDef(
                        "LUBE_ABNORMAL",
                        "润滑异常",
                        false,
                        true,
                        null,
                        List.of(
                                new ModuleDictionaryItemDef(
                                        "OIL_LOW", "油位低", null, 0, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "OIL_DETERIORATED", "油质劣化", null, 1, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "OIL_LEAK", "漏油", null, 2, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "WRONG_OIL", "油品不符", null, 3, null, null, null))));
    }

    public List<ModuleJobDef> jobs() {
        return List.of(
                new ModuleJobDef("pm.plan-wo-generate", "每天 02:30", "计划工单与延期重排", true),
                new ModuleJobDef("pm.condition-forecast", "每天 03:30", "按有效测量预测触限，开关关闭时不计算", true),
                new ModuleJobDef("pm.lube-overdue", "每天 08:00", "维护和润滑逾期", true),
                new ModuleJobDef("pm.proc-activate", "每天 00:00", "规程生效", true));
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
        return "来源或权限失效时保留到期原件，暂停办理";
    }
}
