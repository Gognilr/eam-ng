package com.plant.eam.specialty;

import com.plant.eam.common.module.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class SpecialtyModuleDescriptor implements EamModule {
    public String code() {
        return "specialty";
    }

    public String name() {
        return "专业管理";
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
                "pm",
                "inspection",
                "maint",
                "audit",
                "file",
                "config",
                "schedule",
                "notify",
                "print",
                "moc",
                "approval",
                "lifecycle",
                "rule");
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef(
                        "specialty:compliance:view", code(), "查看合规", "ACTION", null, 0),
                new ModulePermissionDef(
                        "specialty:compliance:edit", code(), "编制项目", "ACTION", null, 1),
                new ModulePermissionDef(
                        "specialty:compliance:execute", code(), "执行检验", "ACTION", null, 2),
                new ModulePermissionDef("specialty:se:view", code(), "台账导出", "ACTION", null, 3),
                new ModulePermissionDef("specialty:se:config", code(), "配置周期", "ACTION", null, 4),
                new ModulePermissionDef("specialty:se:manage", code(), "年度自检", "ACTION", null, 5),
                new ModulePermissionDef("specialty:meter:view", code(), "查看计量", "ACTION", null, 6),
                new ModulePermissionDef("specialty:meter:edit", code(), "计量送检", "ACTION", null, 7),
                new ModulePermissionDef(
                        "specialty:rad:edit", code(), "放射源档案及监测", "ACTION", null, 8),
                new ModulePermissionDef("specialty:elec:config", code(), "电试项目", "ACTION", null, 9),
                new ModulePermissionDef("specialty:elec:edit", code(), "电气试验", "ACTION", null, 10),
                new ModulePermissionDef(
                        "specialty:elec:relay", code(), "继电保护定值", "ACTION", null, 11),
                new ModulePermissionDef(
                        "specialty:interlock:view", code(), "查看回路", "ACTION", null, 12),
                new ModulePermissionDef(
                        "specialty:interlock:edit", code(), "回路与定值", "ACTION", null, 13),
                new ModulePermissionDef(
                        "specialty:interlock:test", code(), "联锁试验", "ACTION", null, 14),
                new ModulePermissionDef("specialty:tml:edit", code(), "测厚点", "ACTION", null, 15),
                new ModulePermissionDef("specialty:tml:record", code(), "记录测厚", "ACTION", null, 16),
                new ModulePermissionDef("specialty:ldar:edit", code(), "密封点", "ACTION", null, 17),
                new ModulePermissionDef(
                        "specialty:ldar:record", code(), "泄漏检测修复", "ACTION", null, 18),
                new ModulePermissionDef(
                        "specialty:ndt:request", code(), "无损检测委托", "ACTION", null, 19),
                new ModulePermissionDef("specialty:ndt:record", code(), "探伤结果", "ACTION", null, 20),
                new ModulePermissionDef("specialty:weld:edit", code(), "焊口管理", "ACTION", null, 21),
                new ModulePermissionDef(
                        "specialty:energy:view", code(), "查看专业联系单", "ACTION", null, 22),
                new ModulePermissionDef(
                        "specialty:energy:apply", code(), "申请专业联系单", "ACTION", null, 23),
                new ModulePermissionDef(
                        "specialty:energy:act", code(), "核准与现场办理", "ACTION", null, 24));
    }

    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "specialty:compliance:list",
                        code(),
                        null,
                        name(),
                        "/specialty",
                        null,
                        null,
                        410),
                new ModuleMenuDef(
                        "specialty:energy:list",
                        code(),
                        null,
                        "专业联系单",
                        "/specialty/energy",
                        null,
                        "specialty:energy:view",
                        412),
                new ModuleMenuDef(
                        "specialty:record:list",
                        code(),
                        null,
                        "专业记录",
                        "/specialty/records",
                        null,
                        "specialty:compliance:view",
                        411));
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of(
                new ModuleDocTypeDef(
                        "COMPLIANCE",
                        name(),
                        code(),
                        "specialty.compliance_task",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of("COMPLIANCE_REPORT"),
                        "/specialty/{id}"),
                new ModuleDocTypeDef(
                        "ENERGY",
                        "专业联系单",
                        code(),
                        "specialty.energy",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/specialty/energy/{id}"),
                new ModuleDocTypeDef(
                        "PROFESSIONAL",
                        "专业记录",
                        code(),
                        "specialty.professional",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of("COMPLIANCE_REPORT"),
                        "/specialty/records/{id}"),
                new ModuleDocTypeDef(
                        "INTERLOCK",
                        "联锁回路",
                        code(),
                        "specialty.professional",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/specialty/records/{id}"),
                new ModuleDocTypeDef(
                        "RELAY_SETTING",
                        "继保定值单",
                        code(),
                        "specialty.professional",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        "RELAY_SETTING",
                        List.of(),
                        "/specialty/records/{id}"),
                new ModuleDocTypeDef(
                        "LDAR_READING",
                        "密封点检测",
                        code(),
                        "specialty.professional",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/specialty/records/{id}"),
                new ModuleDocTypeDef(
                        "NDT_REQUEST",
                        "无损检测委托",
                        code(),
                        "specialty.professional",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        "NDT_REQUEST",
                        List.of(),
                        "/specialty/records/{id}"));
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of(
                new ModuleDictionaryTypeDef("WELD_PROJECT", "焊接合格项目", true, true, null, List.of()),
                new ModuleDictionaryTypeDef("SE_CATALOG", "特种设备种类", true, true, null, List.of()),
                new ModuleDictionaryTypeDef(
                        "COMPLIANCE_CONCLUSION",
                        "检验检测结论",
                        false,
                        true,
                        null,
                        List.of(
                                new ModuleDictionaryItemDef(
                                        "PASS", "合格", null, 0, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "CONDITIONAL", "有条件使用", null, 1, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "FAIL", "不合格", null, 2, null, null, null))));
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of(
                new ModuleRuleSetTypeDef(
                        "SPEC_RELAY_FLOW",
                        "定值审批",
                        "RELAY_SETTING",
                        List.of(
                                new ModuleRuleFactDef(
                                        "relay.voltageLevel",
                                        "relay.voltageLevel",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "relay.voltageLevel",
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
                                        "equipment.specialtyCode",
                                        "equipment.specialtyCode",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "equipment.specialtyCode",
                                        null),
                                new ModuleRuleFactDef(
                                        "ownerOrgId",
                                        "ownerOrgId",
                                        RuleFactType.ORG,
                                        null,
                                        name(),
                                        "ownerOrgId",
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
                        "B10 §5"),
                new ModuleRuleSetTypeDef(
                        "SPEC_TML_ALERT",
                        "测厚预警",
                        "PROFESSIONAL",
                        List.of(
                                new ModuleRuleFactDef(
                                        "tml.thicknessMargin",
                                        "tml.thicknessMargin",
                                        RuleFactType.NUMBER,
                                        null,
                                        name(),
                                        "tml.thicknessMargin",
                                        null),
                                new ModuleRuleFactDef(
                                        "tml.remainingLifeYears",
                                        "tml.remainingLifeYears",
                                        RuleFactType.NUMBER,
                                        null,
                                        name(),
                                        "tml.remainingLifeYears",
                                        null),
                                new ModuleRuleFactDef(
                                        "equipment.criticality",
                                        "equipment.criticality",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "equipment.criticality",
                                        null)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "level",
                                        "level",
                                        RuleOutputType.STRING,
                                        true,
                                        null,
                                        false,
                                        null),
                                new ModuleRuleOutputDef(
                                        "suggestion",
                                        "suggestion",
                                        RuleOutputType.TEXT,
                                        true,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B10 §5"),
                new ModuleRuleSetTypeDef(
                        "SPEC_LDAR_THRESHOLD",
                        "密封点检测阈值",
                        "PROFESSIONAL",
                        List.of(
                                new ModuleRuleFactDef(
                                        "ldar.componentType",
                                        "ldar.componentType",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "ldar.componentType",
                                        null),
                                new ModuleRuleFactDef(
                                        "ldar.medium",
                                        "ldar.medium",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "ldar.medium",
                                        null),
                                new ModuleRuleFactDef(
                                        "ldar.region",
                                        "ldar.region",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "ldar.region",
                                        null),
                                new ModuleRuleFactDef(
                                        "equipment.criticality",
                                        "equipment.criticality",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "equipment.criticality",
                                        null)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "thresholdPpm",
                                        "thresholdPpm",
                                        RuleOutputType.NUMBER,
                                        true,
                                        null,
                                        false,
                                        null),
                                new ModuleRuleOutputDef(
                                        "firstRepairDays",
                                        "firstRepairDays",
                                        RuleOutputType.INTEGER,
                                        true,
                                        null,
                                        false,
                                        null),
                                new ModuleRuleOutputDef(
                                        "finalRepairDays",
                                        "finalRepairDays",
                                        RuleOutputType.INTEGER,
                                        true,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B10 §5"));
    }

    public List<ModuleNotifyEventDef> notifyEvents() {
        return List.of(
                new ModuleNotifyEventDef(
                        "specialty.energy.overdue",
                        NotifyCategory.URGENT,
                        List.of(),
                        "ENERGY",
                        false),
                new ModuleNotifyEventDef(
                        "specialty.compliance.due",
                        NotifyCategory.DUE,
                        List.of(),
                        "COMPLIANCE",
                        true),
                new ModuleNotifyEventDef(
                        "specialty.compliance.overdue",
                        NotifyCategory.WARNING,
                        List.of(),
                        "COMPLIANCE",
                        false),
                new ModuleNotifyEventDef(
                        "specialty.tml.alert",
                        NotifyCategory.WARNING,
                        List.of(),
                        "PROFESSIONAL",
                        false),
                new ModuleNotifyEventDef(
                        "specialty.ldar.leak-found",
                        NotifyCategory.WARNING,
                        List.of(),
                        "PROFESSIONAL",
                        false),
                new ModuleNotifyEventDef(
                        "specialty.ldar.repair-overdue",
                        NotifyCategory.WARNING,
                        List.of(),
                        "PROFESSIONAL",
                        false),
                new ModuleNotifyEventDef(
                        "specialty.rad.license-expiring",
                        NotifyCategory.WARNING,
                        List.of(),
                        "PROFESSIONAL",
                        false),
                new ModuleNotifyEventDef(
                        "specialty.record.due",
                        NotifyCategory.WARNING,
                        List.of(),
                        "PROFESSIONAL",
                        false));
    }

    public List<ModuleJobDef> jobs() {
        return List.of(
                new ModuleJobDef("specialty.energy-due", "每分钟", "联锁摘除逾期", true),
                new ModuleJobDef("specialty.compliance-remind", "每天 07:00", "合规到期与停机待办", true),
                new ModuleJobDef("specialty.professional-due", "每天 08:00", "专业检测、许可期限与修复提醒", true));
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
