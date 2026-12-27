package com.plant.eam.maint;

import static com.plant.eam.common.module.RuleHitPolicy.*;
import static com.plant.eam.common.module.RuleOutputType.*;

import com.plant.eam.common.module.*;
import java.util.*;

/** B04 第六节，声明受理涉及的七项规则，不提供规则内容。 */
final class MaintRules {
    private MaintRules() {}

    static ModuleRuleFactDef fact(String key, String label, RuleFactType type) {
        return new ModuleRuleFactDef(
                key, label, type, null, MaintModuleDescriptor.DISPLAY_NAME, label, null);
    }

    static ModuleRuleOutputDef out(
            String key, String label, RuleOutputType type, boolean required) {
        return new ModuleRuleOutputDef(key, label, type, required, null, false, null);
    }

    static ModuleRuleSetTypeDef type(
            String code,
            String name,
            RuleHitPolicy policy,
            List<ModuleRuleFactDef> facts,
            ModuleRuleOutputDef... outputs) {
        return new ModuleRuleSetTypeDef(
                code, name, "WO", facts, List.of(outputs), Set.of(policy), policy, "B04 §6");
    }

    static List<ModuleRuleSetTypeDef> types() {
        var type = fact("wo.type", "工单类型", RuleFactType.STRING);
        var money = fact("wo.estCostTotal", "已确认预估费用", RuleFactType.MONEY);
        var priority = fact("wo.priority", "优先级", RuleFactType.STRING);
        var specialty = fact("equipment.specialtyCode", "专业", RuleFactType.STRING);
        var mode = fact("wo.repairMode", "已确认维修方式", RuleFactType.STRING);
        var critical = fact("equipment.criticality", "关键性", RuleFactType.STRING);
        var base =
                List.of(
                        type,
                        money,
                        priority,
                        specialty,
                        mode,
                        critical,
                        fact("wo.needShutdown", "需停机", RuleFactType.BOOLEAN),
                        fact("wo.source", "来源", RuleFactType.STRING),
                        fact("wo.ownerOrgId", "属地", RuleFactType.ORG),
                        fact("equipment.specialEquipment", "特种设备", RuleFactType.BOOLEAN));
        var acceptance = new ArrayList<>(base);
        acceptance.add(fact("wo.actCostTotal", "实际费用", RuleFactType.MONEY));
        return List.of(
                type(
                        "MAINT_STAGE",
                        "阶段启用",
                        MERGE,
                        base,
                        out("TERRITORY_CONFIRM", "属地确认", BOOLEAN, true),
                        out("EVALUATION", "评估", BOOLEAN, true),
                        out("APPROVAL", "审批", BOOLEAN, true),
                        out("ACCEPTANCE", "验收", BOOLEAN, true)),
                type("MAINT_FLOW", "审批流程", FIRST, base, out("flowCode", "审批流程", FLOW_CODE, true)),
                type(
                        "MAINT_DISPATCH",
                        "派工推荐",
                        FIRST,
                        List.of(
                                type,
                                specialty,
                                mode,
                                fact("location.unitId", "装置", RuleFactType.LOCATION)),
                        out("execUnitKind", "单位类别", STRING, false),
                        out("execOrgId", "执行单位", ORG, false),
                        out("execContractorId", "执行单位名录", STRING, false),
                        out("execLeaderId", "执行负责人", PERSON, false)),
                type(
                        "MAINT_SLA",
                        "响应和完成时限",
                        FIRST,
                        List.of(type, priority, critical),
                        out("responseMin", "响应分钟", INTEGER, true),
                        out("completeHours", "完成小时", INTEGER, false),
                        out("remindBeforeMin", "提前提醒分钟", INTEGER, false),
                        out("pauseStopsClock", "暂停停止计时", BOOLEAN, true)),
                type("MAINT_ACCEPT", "验收层级", MERGE, acceptance, out("levels", "验收层级", JSON, true)),
                type(
                        "MAINT_REWORK",
                        "返修判定",
                        FIRST,
                        List.of(type, fact("equipment.classId", "设备分类", RuleFactType.CLASS)),
                        out("reworkDays", "返修天数", INTEGER, true),
                        out("samePartRequired", "同一部位", BOOLEAN, true)),
                type(
                        "MAINT_PROJECT_BOUNDARY",
                        "项目分界",
                        FIRST,
                        List.of(type, money),
                        out("action", "处理方式", STRING, true),
                        out("message", "提示", TEXT, false)));
    }
}
