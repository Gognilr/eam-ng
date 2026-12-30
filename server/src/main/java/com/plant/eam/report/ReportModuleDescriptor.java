package com.plant.eam.report;

import com.plant.eam.common.module.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class ReportModuleDescriptor implements EamModule {
    public String code() {
        return "report";
    }

    public String name() {
        return "报表";
    }

    public boolean toggleable() {
        return false;
    }

    public Set<String> dependsOn() {
        return Set.of(
                "iam",
                "authz",
                "org",
                "audit",
                "config",
                "approval",
                "rule",
                "print",
                "notify",
                "feature");
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("report:kpi:view", code(), "指标试算", "ACTION", null, 0),
                new ModulePermissionDef("report:manual:fill", code(), "手工补录", "ACTION", null, 1),
                new ModulePermissionDef("report:monthly:view", code(), "月报查看", "ACTION", null, 2),
                new ModulePermissionDef("report:monthly:edit", code(), "月报编制", "ACTION", null, 3),
                new ModulePermissionDef("report:config:edit", code(), "统计配置", "ACTION", null, 4),
                new ModulePermissionDef("report:target:edit", code(), "目标值", "ACTION", null, 5),
                new ModulePermissionDef("report:dashboard:view", code(), "管理看板", "ACTION", null, 6),
                new ModulePermissionDef("report:query:use", code(), "自助查询", "ACTION", null, 7),
                new ModulePermissionDef("report:rpt:two-rate", code(), "两率", "ACTION", null, 8),
                new ModulePermissionDef("report:rpt:equipment", code(), "设备", "ACTION", null, 9),
                new ModulePermissionDef(
                        "report:rpt:failure-analysis", code(), "故障分析", "ACTION", null, 10),
                new ModulePermissionDef(
                        "report:rpt:maint-cost", code(), "维修费用", "ACTION", null, 11),
                new ModulePermissionDef("report:rpt:pm", code(), "预防维护", "ACTION", null, 12),
                new ModulePermissionDef("report:rpt:plan", code(), "检维修计划", "ACTION", null, 13),
                new ModulePermissionDef(
                        "report:rpt:exec-unit-perf", code(), "执行单位绩效", "ACTION", null, 14),
                new ModulePermissionDef("report:rpt:specialty", code(), "专业管理", "ACTION", null, 15),
                new ModulePermissionDef(
                        "report:rpt:spare-usage", code(), "备件使用", "ACTION", null, 16),
                new ModulePermissionDef("report:rpt:runtime", code(), "运行", "ACTION", null, 17),
                new ModulePermissionDef("report:rpt:lube", code(), "润滑", "ACTION", null, 18),
                new ModulePermissionDef("report:rpt:workshop", code(), "车间设备", "ACTION", null, 19),
                new ModulePermissionDef(
                        "report:rpt:inspection", code(), "巡检执行", "ACTION", null, 20),
                new ModulePermissionDef("report:rpt:anomaly", code(), "异常", "ACTION", null, 21),
                new ModulePermissionDef("report:rpt:orders", code(), "工单", "ACTION", null, 22),
                new ModulePermissionDef("report:rpt:due", code(), "到期清单", "ACTION", null, 23),
                new ModulePermissionDef("report:rpt:hazard", code(), "隐患", "ACTION", null, 24),
                new ModulePermissionDef("report:rpt:permit", code(), "作业许可", "ACTION", null, 25),
                new ModulePermissionDef("report:rpt:contractor", code(), "承包商", "ACTION", null, 26),
                new ModulePermissionDef("report:rpt:risk", code(), "风险", "ACTION", null, 27),
                new ModulePermissionDef("report:rpt:entry", code(), "入厂人次", "ACTION", null, 28),
                new ModulePermissionDef("report:rpt:material", code(), "物资进出", "ACTION", null, 29),
                new ModulePermissionDef(
                        "report:rpt:external-repair", code(), "外修在外", "ACTION", null, 30),
                new ModulePermissionDef("report:rpt:project", code(), "工程", "ACTION", null, 31),
                new ModulePermissionDef("report:rpt:act", code(), "评选", "ACTION", null, 32));
    }

    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "report:kpi:list",
                        code(),
                        null,
                        name(),
                        "/report",
                        null,
                        "report:kpi:view",
                        420),
                new ModuleMenuDef(
                        "report:dashboard:list",
                        code(),
                        null,
                        "管理看板",
                        "/report/dashboard",
                        null,
                        "report:dashboard:view",
                        421));
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of(
                new ModuleDocTypeDef(
                        "MONTHLY_REPORT",
                        "月报",
                        code(),
                        "report.monthly_report",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        "MONTHLY_REPORT",
                        List.of(),
                        "/report/monthly/{id}"),
                new ModuleDocTypeDef(
                        "REPORT",
                        name(),
                        code(),
                        "report.manual_fill",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/report/{id}"));
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of();
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of(
                new ModuleRuleSetTypeDef(
                        "RPT_MONTHLY_FLOW",
                        "月报审核",
                        "MONTHLY_REPORT",
                        List.of(
                                new ModuleRuleFactDef(
                                        "report.type",
                                        "月报类型",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "类型",
                                        null)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "flowCode",
                                        "审核流程",
                                        RuleOutputType.FLOW_CODE,
                                        true,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B13 §2.3"));
    }

    public List<ModuleNotifyEventDef> notifyEvents() {
        return List.of(
                new ModuleNotifyEventDef(
                        "report.monthly.draft-ready",
                        NotifyCategory.RESULT,
                        List.of(),
                        "MONTHLY_REPORT",
                        false),
                new ModuleNotifyEventDef(
                        "report.monthly.published",
                        NotifyCategory.RESULT,
                        List.of(),
                        "MONTHLY_REPORT",
                        false),
                new ModuleNotifyEventDef(
                        "report.monthly.overdue",
                        NotifyCategory.DUE,
                        List.of(),
                        "MONTHLY_REPORT",
                        true));
    }

    public List<ModuleJobDef> jobs() {
        return List.of(
                new ModuleJobDef("report.nightly", "每日 00:20", "前日及月度指标试算", true),
                new ModuleJobDef("report.monthly-draft", "每月 1 日 06:00", "按已登记范围生成月报草稿", true),
                new ModuleJobDef("report.manual-reminder", "每日 08:00", "补录逾期提醒", true));
    }

    public List<ModuleExtensionDef> extensions() {
        return List.of();
    }

    public List<ModuleSyncDatasetDef> syncDatasets() {
        return List.of();
    }

    public String degradationNote() {
        return "缺少原始依据时标为待核";
    }
}
