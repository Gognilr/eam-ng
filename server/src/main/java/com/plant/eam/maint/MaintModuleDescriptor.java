package com.plant.eam.maint;

import com.plant.eam.common.module.*;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 09 §7、P3 §1.1：Q-643 登记受理能力，不配置生产角色及默认规则。 */
@Component
class MaintModuleDescriptor implements EamModule {
    // hardcode-ok: 02 §3 模块显示名是总规格指定的固定名称，不是岗位、人员或授权规则。
    static final String DISPLAY_NAME = "维修工单";

    public String code() {
        return "maint";
    }

    public String name() {
        return DISPLAY_NAME;
    }

    public Set<String> dependsOn() {
        return Set.of(
                "config",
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
                new ModulePermissionDef("maint:wo:execute", "maint", "执行工单", "ACTION", null, 7));
    }

    public List<ModuleMenuDef> menus() {
        return List.of();
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return MaintRules.types();
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of(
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
        return List.of();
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
        return List.of();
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
