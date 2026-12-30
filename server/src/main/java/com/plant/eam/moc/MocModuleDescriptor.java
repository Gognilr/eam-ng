package com.plant.eam.moc;

import com.plant.eam.common.module.*;
import java.util.*;

@org.springframework.stereotype.Component
class MocModuleDescriptor implements EamModule {
    public String code() {
        return "moc";
    }

    public String name() {
        return "变更管理";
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
                "notify");
    }

    public boolean toggleable() {
        return false;
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("moc:moc:view", code(), "查询变更", "ACTION", null, 0),
                new ModulePermissionDef("moc:moc:apply", code(), "申请变更", "ACTION", null, 1),
                new ModulePermissionDef("moc:moc:assess", code(), "风险评估", "ACTION", null, 2),
                new ModulePermissionDef("moc:moc:manage", code(), "管理实施", "ACTION", null, 3),
                new ModulePermissionDef("moc:moc:verify", code(), "关闭验证", "ACTION", null, 4),
                new ModulePermissionDef("moc:config:edit", code(), "配置检查表", "ACTION", null, 5));
    }

    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "moc:moc:list",
                        code(),
                        null,
                        name(),
                        "/moc/mocs",
                        null,
                        "moc:moc:view",
                        380));
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of(
                new ModuleDocTypeDef(
                        "MOC",
                        name(),
                        code(),
                        "moc.moc",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        "MOC",
                        List.of(),
                        "/moc/mocs/{id}"));
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of(
                new ModuleRuleSetTypeDef(
                        "MOC_LEVEL",
                        "变更分级",
                        "MOC",
                        List.of(
                                new ModuleRuleFactDef(
                                        "moc.type",
                                        "moc.type",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "moc.type",
                                        null),
                                new ModuleRuleFactDef(
                                        "moc.temporary",
                                        "moc.temporary",
                                        RuleFactType.BOOLEAN,
                                        null,
                                        name(),
                                        "moc.temporary",
                                        null),
                                new ModuleRuleFactDef(
                                        "moc.affectsSis",
                                        "moc.affectsSis",
                                        RuleFactType.BOOLEAN,
                                        null,
                                        name(),
                                        "moc.affectsSis",
                                        null),
                                new ModuleRuleFactDef(
                                        "moc.affectsSpecialEquipment",
                                        "moc.affectsSpecialEquipment",
                                        RuleFactType.BOOLEAN,
                                        null,
                                        name(),
                                        "moc.affectsSpecialEquipment",
                                        null),
                                new ModuleRuleFactDef(
                                        "moc.affectedUnitCount",
                                        "moc.affectedUnitCount",
                                        RuleFactType.INTEGER,
                                        null,
                                        name(),
                                        "moc.affectedUnitCount",
                                        null),
                                new ModuleRuleFactDef(
                                        "moc.source",
                                        "moc.source",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "moc.source",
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
                                        "assessMethod",
                                        "assessMethod",
                                        RuleOutputType.STRING,
                                        true,
                                        null,
                                        false,
                                        null),
                                new ModuleRuleOutputDef(
                                        "needsPssr",
                                        "needsPssr",
                                        RuleOutputType.BOOLEAN,
                                        true,
                                        null,
                                        false,
                                        null),
                                new ModuleRuleOutputDef(
                                        "allowEmergency",
                                        "allowEmergency",
                                        RuleOutputType.BOOLEAN,
                                        true,
                                        null,
                                        false,
                                        null),
                                new ModuleRuleOutputDef(
                                        "emergencyHours",
                                        "emergencyHours",
                                        RuleOutputType.INTEGER,
                                        false,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B11 §5"),
                new ModuleRuleSetTypeDef(
                        "MOC_FLOW",
                        "变更审批",
                        "MOC",
                        List.of(
                                new ModuleRuleFactDef(
                                        "moc.level",
                                        "moc.level",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "moc.level",
                                        null),
                                new ModuleRuleFactDef(
                                        "moc.type",
                                        "moc.type",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "moc.type",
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
                        "B11 §5"));
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of(
                new ModuleDictionaryTypeDef(
                        "MOC_TYPE",
                        "变更类型",
                        false,
                        true,
                        null,
                        List.of(
                                new ModuleDictionaryItemDef(
                                        "PROCESS", "工艺", null, 0, null, Map.of(), null),
                                new ModuleDictionaryItemDef(
                                        "EQUIPMENT", "设备设施", null, 1, null, Map.of(), null),
                                new ModuleDictionaryItemDef(
                                        "INSTRUMENT", "仪表与联锁", null, 2, null, Map.of(), null),
                                new ModuleDictionaryItemDef(
                                        "MATERIAL", "原料及辅料", null, 3, null, Map.of(), null),
                                new ModuleDictionaryItemDef(
                                        "OTHER", "其他", null, 4, null, Map.of(), null))));
    }

    public List<ModuleNotifyEventDef> notifyEvents() {
        return List.of(
                new ModuleNotifyEventDef(
                        "moc.moc.approved", NotifyCategory.RESULT, List.of(), "MOC", false),
                new ModuleNotifyEventDef(
                        "moc.moc.closed", NotifyCategory.RESULT, List.of(), "MOC", false),
                new ModuleNotifyEventDef(
                        "moc.moc.temporary-expiring",
                        NotifyCategory.RESULT,
                        List.of(),
                        "MOC",
                        false),
                new ModuleNotifyEventDef(
                        "moc.moc.temporary-expired",
                        NotifyCategory.RESULT,
                        List.of(),
                        "MOC",
                        false),
                new ModuleNotifyEventDef(
                        "moc.moc.emergency-overdue",
                        NotifyCategory.RESULT,
                        List.of(),
                        "MOC",
                        false));
    }

    public List<ModuleJobDef> jobs() {
        return List.of(
                new ModuleJobDef("moc.temporary-expiry", "每天 07:00", "临时变更到期", true),
                new ModuleJobDef("moc.emergency-overdue", "每天 08:00", "紧急变更超期", true));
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
