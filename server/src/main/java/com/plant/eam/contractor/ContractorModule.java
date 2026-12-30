package com.plant.eam.contractor;

import com.plant.eam.common.module.*;
import java.util.*;

@org.springframework.stereotype.Component
class ContractorModule implements EamModule {
    public String code() {
        return "contractor";
    }

    public String name() {
        return "外来人员与入厂";
    }

    public boolean toggleable() {
        return false;
    }

    public Set<String> dependsOn() {
        return Set.of(
                "org",
                "authz",
                "iam",
                "file",
                "approval",
                "rule",
                "audit",
                "config",
                "notify",
                "lifecycle",
                "knowledge",
                "asset",
                "integration");
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef(
                        "contractor:company:view", code(), "查看单位名录", "ACTION", null, 0),
                new ModulePermissionDef(
                        "contractor:company:edit", code(), "维护准入", "ACTION", null, 1),
                new ModulePermissionDef(
                        "contractor:person:view", code(), "查看人员", "ACTION", null, 2),
                new ModulePermissionDef(
                        "contractor:person:edit", code(), "建档与证照", "ACTION", null, 3),
                new ModulePermissionDef(
                        "contractor:pii:reveal", code(), "显示身份证号", "ACTION", null, 4),
                new ModulePermissionDef(
                        "contractor:blacklist:edit", code(), "管理限制", "ACTION", null, 5),
                new ModulePermissionDef("contractor:exam:view", code(), "查看考试", "ACTION", null, 6),
                new ModulePermissionDef("contractor:exam:edit", code(), "考试配置", "ACTION", null, 7),
                new ModulePermissionDef("contractor:exam:proctor", code(), "监考", "ACTION", null, 8),
                new ModulePermissionDef(
                        "contractor:entry:view", code(), "查看入厂许可", "ACTION", null, 9),
                new ModulePermissionDef(
                        "contractor:entry:apply", code(), "办理入厂申请", "ACTION", null, 10),
                new ModulePermissionDef(
                        "contractor:pass:view", code(), "查看准入证", "ACTION", null, 11),
                new ModulePermissionDef(
                        "contractor:pass:issue", code(), "制证和撤销", "ACTION", null, 12),
                new ModulePermissionDef(
                        "contractor:presence:view", code(), "在场与清点", "ACTION", null, 13),
                new ModulePermissionDef(
                        "contractor:access:config", code(), "门禁映射与交换", "ACTION", null, 14),
                new ModulePermissionDef(
                        "contractor:gate:operate", code(), "出入核验", "ACTION", null, 15),
                new ModulePermissionDef(
                        "contractor:material:view", code(), "查看物资", "ACTION", null, 16),
                new ModulePermissionDef(
                        "contractor:material:apply", code(), "办理物资", "ACTION", null, 17),
                new ModulePermissionDef(
                        "contractor:video:config", code(), "摄像头配置", "ACTION", null, 18),
                new ModulePermissionDef(
                        "contractor:video:view", code(), "查看视频", "ACTION", null, 19));
    }

    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "contractor:company:list",
                        code(),
                        null,
                        "承包商准入",
                        "/contractor",
                        null,
                        "contractor:company:view",
                        380),
                new ModuleMenuDef(
                        "contractor:training:list",
                        code(),
                        null,
                        "培训与考试",
                        "/contractor/training",
                        null,
                        "contractor:exam:view",
                        381),
                new ModuleMenuDef(
                        "contractor:entries:list",
                        code(),
                        null,
                        "入厂许可",
                        "/contractor/entries",
                        null,
                        "contractor:entry:view",
                        382),
                new ModuleMenuDef(
                        "contractor:passes:list",
                        code(),
                        null,
                        "准入制证",
                        "/contractor/passes",
                        null,
                        "contractor:pass:view",
                        383),
                new ModuleMenuDef(
                        "contractor:presence:list",
                        code(),
                        null,
                        "在场与清点",
                        "/contractor/presence",
                        null,
                        "contractor:presence:view",
                        384),
                new ModuleMenuDef(
                        "contractor:access:list",
                        code(),
                        null,
                        "门禁对账",
                        "/contractor/access",
                        null,
                        "contractor:access:config",
                        385),
                new ModuleMenuDef(
                        "contractor:gate:list",
                        code(),
                        null,
                        "出入核验",
                        "/contractor/gate",
                        null,
                        "contractor:gate:operate",
                        386),
                new ModuleMenuDef(
                        "contractor:materials:list",
                        code(),
                        null,
                        "物资与放行",
                        "/contractor/materials",
                        null,
                        "contractor:material:view",
                        387),
                new ModuleMenuDef(
                        "contractor:cameras:list",
                        code(),
                        null,
                        "视频联动",
                        "/contractor/cameras",
                        null,
                        "contractor:video:config",
                        388));
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of(
                new ModuleDocTypeDef(
                        "ENTRY_PERMIT",
                        "入厂许可",
                        code(),
                        "contractor.entry_permit",
                        List.of("owner_org_id"),
                        "specialty_code",
                        null,
                        null,
                        List.of(),
                        "/contractor/entries/{id}"),
                new ModuleDocTypeDef(
                        "MATERIAL_PASS",
                        "物资放行",
                        code(),
                        "contractor.material_pass",
                        List.of("owner_org_id"),
                        "specialty_code",
                        null,
                        null,
                        List.of(),
                        "/contractor/materials/{id}"),
                new ModuleDocTypeDef(
                        "CONTRACTOR_ADMISSION",
                        "外来人员与入厂",
                        code(),
                        "contractor.company_admission",
                        List.of(),
                        null,
                        null,
                        null,
                        List.of(),
                        "/contractor/admissions/{id}"),
                new ModuleDocTypeDef(
                        "CONTRACTOR_COMPANY",
                        "单位档案",
                        code(),
                        "contractor.company",
                        List.of("owner_org_id"),
                        "specialty_code",
                        null,
                        null,
                        List.of(),
                        "/contractor/companies/{id}"));
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of(
                new ModuleRuleSetTypeDef(
                        "CTR_ENTRY_REQUIREMENT",
                        "准入要求",
                        "ENTRY_PERMIT",
                        List.of(
                                new ModuleRuleFactDef(
                                        "entry.type",
                                        "entry.type",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "准入要求",
                                        null)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "trainingLevels",
                                        "准入要求",
                                        RuleOutputType.STRING,
                                        true,
                                        null,
                                        true,
                                        null),
                                new ModuleRuleOutputDef(
                                        "noticeOnly",
                                        "准入要求",
                                        RuleOutputType.BOOLEAN,
                                        true,
                                        null,
                                        false,
                                        null),
                                new ModuleRuleOutputDef(
                                        "escortRequired",
                                        "准入要求",
                                        RuleOutputType.BOOLEAN,
                                        true,
                                        null,
                                        false,
                                        null),
                                new ModuleRuleOutputDef(
                                        "canBeWorker",
                                        "准入要求",
                                        RuleOutputType.BOOLEAN,
                                        true,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B07 §5"),
                new ModuleRuleSetTypeDef(
                        "CTR_ENTRY_FLOW",
                        "属地与安全审批",
                        "ENTRY_PERMIT",
                        List.of(
                                new ModuleRuleFactDef(
                                        "entry.type",
                                        "entry.type",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "属地与安全审批",
                                        null),
                                new ModuleRuleFactDef(
                                        "entry.carriesCamera",
                                        "entry.carriesCamera",
                                        RuleFactType.BOOLEAN,
                                        null,
                                        name(),
                                        "属地与安全审批",
                                        null),
                                new ModuleRuleFactDef(
                                        "entry.keyArea",
                                        "entry.keyArea",
                                        RuleFactType.BOOLEAN,
                                        null,
                                        name(),
                                        "属地与安全审批",
                                        null),
                                new ModuleRuleFactDef(
                                        "entry.days",
                                        "entry.days",
                                        RuleFactType.INTEGER,
                                        null,
                                        name(),
                                        "属地与安全审批",
                                        null),
                                new ModuleRuleFactDef(
                                        "entry.ownerOrgId",
                                        "entry.ownerOrgId",
                                        RuleFactType.ORG,
                                        null,
                                        name(),
                                        "属地与安全审批",
                                        null),
                                new ModuleRuleFactDef(
                                        "entry.leaderRequired",
                                        "entry.leaderRequired",
                                        RuleFactType.BOOLEAN,
                                        null,
                                        name(),
                                        "属地与安全审批",
                                        null)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "flowCode",
                                        "属地与安全审批",
                                        RuleOutputType.FLOW_CODE,
                                        true,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B07 §5"),
                new ModuleRuleSetTypeDef(
                        "CTR_LEADER_FLOW",
                        "条件加签",
                        "ENTRY_PERMIT",
                        List.of(
                                new ModuleRuleFactDef(
                                        "entry.type",
                                        "entry.type",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "条件加签",
                                        null),
                                new ModuleRuleFactDef(
                                        "entry.days",
                                        "entry.days",
                                        RuleFactType.INTEGER,
                                        null,
                                        name(),
                                        "条件加签",
                                        null),
                                new ModuleRuleFactDef(
                                        "entry.carriesCamera",
                                        "entry.carriesCamera",
                                        RuleFactType.BOOLEAN,
                                        null,
                                        name(),
                                        "条件加签",
                                        null),
                                new ModuleRuleFactDef(
                                        "entry.keyArea",
                                        "entry.keyArea",
                                        RuleFactType.BOOLEAN,
                                        null,
                                        name(),
                                        "条件加签",
                                        null)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "flowCode",
                                        "条件加签",
                                        RuleOutputType.FLOW_CODE,
                                        true,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B07 §5"),
                new ModuleRuleSetTypeDef(
                        "CTR_SECURITY_FLOW",
                        "综治审批",
                        "ENTRY_PERMIT",
                        List.of(
                                new ModuleRuleFactDef(
                                        "entry.type",
                                        "entry.type",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "综治审批",
                                        null),
                                new ModuleRuleFactDef(
                                        "entry.ownerOrgId",
                                        "entry.ownerOrgId",
                                        RuleFactType.ORG,
                                        null,
                                        name(),
                                        "综治审批",
                                        null)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "flowCode",
                                        "综治审批",
                                        RuleOutputType.FLOW_CODE,
                                        true,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B07 §5"),
                new ModuleRuleSetTypeDef(
                        "CTR_EXTEND_FLOW",
                        "许可延期",
                        "ENTRY_PERMIT",
                        List.of(
                                new ModuleRuleFactDef(
                                        "extend.days",
                                        "extend.days",
                                        RuleFactType.INTEGER,
                                        null,
                                        name(),
                                        "许可延期",
                                        null),
                                new ModuleRuleFactDef(
                                        "entry.type",
                                        "entry.type",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "许可延期",
                                        null)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "flowCode",
                                        "许可延期",
                                        RuleOutputType.FLOW_CODE,
                                        true,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B07 §5"),
                new ModuleRuleSetTypeDef(
                        "CTR_MATERIAL_FLOW",
                        "财产出厂审批",
                        "MATERIAL_PASS",
                        List.of(
                                new ModuleRuleFactDef(
                                        "material.subKind",
                                        "material.subKind",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "财产出厂审批",
                                        null),
                                new ModuleRuleFactDef(
                                        "material.totalValue",
                                        "material.totalValue",
                                        RuleFactType.MONEY,
                                        null,
                                        name(),
                                        "财产出厂审批",
                                        null),
                                new ModuleRuleFactDef(
                                        "material.applicantOrgId",
                                        "material.applicantOrgId",
                                        RuleFactType.ORG,
                                        null,
                                        name(),
                                        "财产出厂审批",
                                        null)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "flowCode",
                                        "财产出厂审批",
                                        RuleOutputType.FLOW_CODE,
                                        true,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B07 §5"),
                new ModuleRuleSetTypeDef(
                        "CTR_ADMISSION_FLOW",
                        "外来人员与入厂审批",
                        "CONTRACTOR_ADMISSION",
                        List.of(
                                new ModuleRuleFactDef(
                                        "admission.kind",
                                        "审核类型",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "审核类型",
                                        null),
                                new ModuleRuleFactDef(
                                        "company.tags",
                                        "单位标签",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "单位标签",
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
                        "B07 §5"),
                new ModuleRuleSetTypeDef(
                        "CTR_VIOLATION_POINTS",
                        "违章分值",
                        "CONTRACTOR_COMPANY",
                        List.of(
                                new ModuleRuleFactDef(
                                        "hazard.category",
                                        "类别",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "类别",
                                        null),
                                new ModuleRuleFactDef(
                                        "hazard.level",
                                        "级别",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "级别",
                                        null),
                                new ModuleRuleFactDef(
                                        "hazard.behaviorCode",
                                        "行为",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "行为",
                                        null)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "points",
                                        "分值",
                                        RuleOutputType.INTEGER,
                                        true,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "B07 §5"),
                new ModuleRuleSetTypeDef(
                        "CTR_VIOLATION_ACTION",
                        "违章处置",
                        "CONTRACTOR_COMPANY",
                        List.of(
                                new ModuleRuleFactDef(
                                        "person.periodPoints",
                                        "个人年度分",
                                        RuleFactType.INTEGER,
                                        null,
                                        name(),
                                        "个人年度分",
                                        null),
                                new ModuleRuleFactDef(
                                        "company.periodPoints",
                                        "单位年度分",
                                        RuleFactType.INTEGER,
                                        null,
                                        name(),
                                        "单位年度分",
                                        null)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "action",
                                        "处置",
                                        RuleOutputType.STRING,
                                        true,
                                        null,
                                        true,
                                        null),
                                new ModuleRuleOutputDef(
                                        "target",
                                        "对象",
                                        RuleOutputType.STRING,
                                        true,
                                        null,
                                        true,
                                        null)),
                        Set.of(RuleHitPolicy.MERGE),
                        RuleHitPolicy.MERGE,
                        "B07 §5"));
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of(
                new ModuleDictionaryTypeDef(
                        "COMPANY_CERT",
                        "单位资质",
                        false,
                        true,
                        null,
                        List.of(
                                new ModuleDictionaryItemDef(
                                        "BUSINESS_LICENSE", "营业执照", null, 0, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "SAFETY_LICENSE", "安全生产许可证", null, 1, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "QUALIFICATION", "资质证书", null, 2, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "SE_LICENSE", "特种设备安装改造维修许可", null, 3, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "HSE_AGREEMENT", "安全管理协议", null, 4, null, null, null))));
    }

    public List<ModuleNotifyEventDef> notifyEvents() {
        return List.of();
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
        return "资格或来源无法核实时停止办理";
    }
}
