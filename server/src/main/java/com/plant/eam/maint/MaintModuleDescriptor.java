package com.plant.eam.maint;

import com.plant.eam.common.module.*;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 09 §7、P3 §1.1：Q-643 登记受理能力，不配置生产角色及默认规则。 */
@Component
public class MaintModuleDescriptor implements EamModule {
    // hardcode-ok: 02 §3 模块显示名是总规格指定的固定名称，不是岗位、人员或授权规则。
    public static final String DISPLAY_NAME = "维修工单";

    public String code() {
        return "maint";
    }

    public String name() {
        return DISPLAY_NAME;
    }

    public Set<String> dependsOn() {
        return Set.of(
                "config",
                "contractor",
                "schedule",
                "search",
                "iam",
                "org",
                "authz",
                "asset",
                "rule",
                "spare",
                "notify",
                "approval",
                "audit",
                "file",
                "lifecycle");
    }

    public boolean toggleable() {
        return false;
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("maint:wo:view", "maint", "查看工单", "ACTION", null, 0),
                new ModulePermissionDef("maint:wo:create", "maint", "故障报修", "ACTION", null, 1),
                new ModulePermissionDef("maint:wo:evaluate", "maint", "维修评估", "ACTION", null, 2),
                new ModulePermissionDef("maint:wo:territory", "maint", "属地确认", "ACTION", null, 3),
                new ModulePermissionDef("maint:wo:dispatch", "maint", "工单派工", "ACTION", null, 4),
                new ModulePermissionDef("maint:wo:take", "maint", "接单或拒单", "ACTION", null, 5),
                new ModulePermissionDef("maint:wo:return", "maint", "工单退回", "ACTION", null, 6),
                new ModulePermissionDef("maint:wo:execute", "maint", "执行工单", "ACTION", null, 7),
                new ModulePermissionDef("maint:case:view", code(), "故障案例查看", "ACTION", null, 8),
                new ModulePermissionDef("maint:case:review", code(), "故障案例审核", "ACTION", null, 9),
                new ModulePermissionDef("maint:config:edit", code(), "维修配置维护", "ACTION", null, 10),
                new ModulePermissionDef("maint:wo:cost", code(), "维修费用原件", "ACTION", null, 11),
                new ModulePermissionDef("maint:rate:edit", code(), "维修单价维护", "ACTION", null, 12));
    }

    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "maint:wo:list",
                        code(),
                        null,
                        DISPLAY_NAME,
                        "/maint/work-orders",
                        null,
                        "maint:wo:view",
                        330),
                new ModuleMenuDef(
                        "maint:wo:mine",
                        code(),
                        null,
                        "我的工单",
                        "/maint/work-orders/mine",
                        null,
                        "maint:wo:view",
                        331),
                new ModuleMenuDef(
                        "maint:permit:list",
                        code(),
                        null,
                        "工单许可与历史",
                        "/maint/permits",
                        null,
                        "maint:wo:view",
                        334),
                new ModuleMenuDef(
                        "maint:case:list",
                        code(),
                        null,
                        "故障库",
                        "/maint/failures",
                        null,
                        "maint:case:view",
                        332),
                new ModuleMenuDef(
                        "maint:config:phenomena",
                        code(),
                        null,
                        "常见现象",
                        "/maint/phenomena",
                        null,
                        "maint:config:edit",
                        333));
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return MaintRules.types();
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of(
                new ModuleDictionaryTypeDef(
                        "WO_PRIORITY",
                        "工单优先级",
                        false,
                        true,
                        null,
                        List.of(
                                new ModuleDictionaryItemDef(
                                        "URGENT", "紧急", null, 0, null, null, null),
                                new ModuleDictionaryItemDef("HIGH", "高", null, 1, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "NORMAL", "一般", null, 2, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "LOW", "低", null, 3, null, null, null))),
                new ModuleDictionaryTypeDef("FAULT_MODE", "故障模式", false, true, null, List.of()),
                new ModuleDictionaryTypeDef("WO_PHENOMENON", "故障现象", true, true, null, List.of()),
                new ModuleDictionaryTypeDef(
                        "FAULT_CAUSE",
                        "故障原因",
                        true,
                        true,
                        null,
                        List.of(
                                new ModuleDictionaryItemDef(
                                        "DESIGN", "设计", null, 0, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "MANUFACTURE", "制造", null, 1, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "INSTALL", "安装", null, 2, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "OPERATION", "操作", null, 3, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "MAINTENANCE", "维护", null, 4, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "WEAR", "磨损老化", null, 5, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "EXTERNAL", "外部因素", null, 6, null, null, null))),
                new ModuleDictionaryTypeDef(
                        "WO_SUSPEND_REASON",
                        "挂起原因",
                        false,
                        true,
                        null,
                        List.of(
                                new ModuleDictionaryItemDef(
                                        "SPARE", "等备件", null, 0, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "SHUTDOWN_WINDOW", "等停机窗口", null, 1, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "PERMIT", "等作业票", null, 2, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "OUTSOURCE", "等外协", null, 3, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "OTHER", "其他", null, 4, null, null, null))),
                new ModuleDictionaryTypeDef("FAULT_MEASURE", "处理措施", false, true, null, List.of()));
    }

    public List<ModuleNotifyEventDef> notifyEvents() {
        var owner =
                new ModuleNotifyVariableDef(
                        "ownerOrgId", RuleFactType.ORG, NotifyVariableSensitivity.BUSINESS);
        var target =
                new ModuleNotifyVariableDef(
                        "execOrgId", RuleFactType.ORG, NotifyVariableSensitivity.BUSINESS, false);
        var kind =
                new ModuleNotifyVariableDef(
                        "subject", RuleFactType.STRING, NotifyVariableSensitivity.BUSINESS);
        var fields = List.of(owner, target);
        return List.of(
                new ModuleNotifyEventDef(
                        "maint.case.pending-review",
                        NotifyCategory.TODO,
                        List.of(owner),
                        "WO",
                        false),
                new ModuleNotifyEventDef(
                        "maint.work-order.submitted", NotifyCategory.TODO, fields, "WO", false),
                new ModuleNotifyEventDef(
                        "maint.work-order.dispatched", NotifyCategory.TODO, fields, "WO", false),
                new ModuleNotifyEventDef(
                        "maint.work-order.taken", NotifyCategory.RESULT, fields, "WO", false),
                new ModuleNotifyEventDef(
                        "maint.work-order.sla-warning",
                        NotifyCategory.WARNING,
                        List.of(owner, target, kind),
                        "WO",
                        false),
                new ModuleNotifyEventDef(
                        "maint.work-order.sla-overdue",
                        NotifyCategory.WARNING,
                        List.of(owner, target, kind),
                        "WO",
                        false));
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of(
                new ModuleDocTypeDef(
                        "WO",
                        DISPLAY_NAME,
                        "maint",
                        "maint.work_order",
                        List.of("owner_org_id", "exec_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/maint/work-orders/{id}"));
    }

    public List<ModuleJobDef> jobs() {
        return List.of(new ModuleJobDef("maint.sla-check", "每五分钟", "维修响应与完成期限提醒", true));
    }

    public List<ModuleExtensionDef> extensions() {
        return List.of();
    }

    public List<ModuleSyncDatasetDef> syncDatasets() {
        return List.of();
    }

    public String degradationNote() {
        return "本模块不可关闭，缺少已发布规则和编号配置时停止受理。";
    }
}
