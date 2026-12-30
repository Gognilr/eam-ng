package com.plant.eam.asset;

import com.plant.eam.common.module.*;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 资产能力及范围归属。Q-674 的四项权限只登记，不配置角色授权。 */
@Component
class AssetModuleDescriptor implements EamModule {
    public String code() {
        return "asset";
    }

    public String name() {
        return "资产与主数据";
    }

    public Set<String> dependsOn() {
        return Set.of(
                "org",
                "authz",
                "audit",
                "lifecycle",
                "search",
                "attr",
                "config",
                "file",
                "print",
                "rule",
                "approval",
                "schedule",
                "iam");
    }

    public boolean toggleable() {
        return false;
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef("asset:location:view", "asset", "查看位置", "ACTION", null, 0),
                new ModulePermissionDef(
                        "asset:location:owner", "asset", "设置位置属地", "ACTION", null, 1),
                new ModulePermissionDef(
                        "asset:location:edit", "asset", "维护位置及主备组", "ACTION", null, 2),
                new ModulePermissionDef("asset:class:view", "asset", "查看设备分类", "ACTION", null, 3),
                new ModulePermissionDef("asset:class:edit", "asset", "维护分类及部位", "ACTION", null, 4),
                new ModulePermissionDef("asset:model:edit", "asset", "维护制造商及型号", "ACTION", null, 5),
                new ModulePermissionDef(
                        "asset:equipment:view", "asset", "查看设备台账", "ACTION", null, 6),
                new ModulePermissionDef(
                        "asset:equipment:edit", "asset", "维护设备台账及子表", "ACTION", null, 7),
                new ModulePermissionDef(
                        "asset:equipment:confirm", "asset", "确认设备主档申请", "ACTION", null, 8),
                new ModulePermissionDef(
                        "asset:equipment:status", "asset", "维护设备状态", "ACTION", null, 8),
                new ModulePermissionDef(
                        "asset:equipment:record", "asset", "登记设备履历", "ACTION", null, 9),
                new ModulePermissionDef(
                        "asset:criticality:edit", "asset", "查看及维护设备关键性评估", "ACTION", null, 10),
                new ModulePermissionDef(
                        "asset:bom:edit", "asset", "查看及维护设备和型号BOM", "ACTION", null, 11),
                new ModulePermissionDef(
                        "asset:change:view", "asset", "查看设备变动申请", "ACTION", null, 12),
                new ModulePermissionDef(
                        "asset:change:apply", "asset", "发起及撤销设备变动申请", "ACTION", null, 13),
                new ModulePermissionDef(
                        "asset:change:execute", "asset", "执行设备变动申请", "ACTION", null, 14),
                new ModulePermissionDef(
                        "asset:change:restore", "asset", "后台恢复报废设备", "ACTION", null, 15),
                new ModulePermissionDef(
                        "asset:label:print", "asset", "打印设备及位置标签", "ACTION", null, 16),
                new ModulePermissionDef(
                        "asset:verify:submit", "asset", "提交现场核对", "ACTION", null, 17),
                new ModulePermissionDef(
                        "asset:verify:review", "asset", "审核现场核对", "ACTION", null, 18),
                new ModulePermissionDef(
                        "asset:quality:view", "asset", "查看主数据完整度", "ACTION", null, 19),
                new ModulePermissionDef(
                        "asset:run-event:record", "asset", "登记和作废设备启停", "ACTION", null, 20));
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of(
                new ModuleDocTypeDef(
                        "EQUIP_MASTER",
                        "设备主档核对",
                        "asset",
                        "asset.equipment_review",
                        List.of(),
                        null,
                        null,
                        null,
                        List.of(),
                        "/asset/equipment-reviews/{id}"),
                new ModuleDocTypeDef(
                        "ASSET_LOCATION",
                        "位置",
                        "asset",
                        "asset.location",
                        List.of("effective_owner_org_id"),
                        null,
                        null,
                        null,
                        List.of(),
                        "/asset/locations/{id}"),
                new ModuleDocTypeDef(
                        "ASSET_CLASS",
                        "设备分类",
                        "asset",
                        "asset.equip_class",
                        List.of(),
                        "specialty_code",
                        "domain_code",
                        null,
                        List.of(),
                        "/asset/classes/{id}"),
                new ModuleDocTypeDef(
                        "EQUIPMENT",
                        "设备",
                        "asset",
                        "asset.equipment",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        "ASSET_EQUIP_CODE",
                        List.of(),
                        "/asset/equipments/{id}"),
                new ModuleDocTypeDef(
                        "EQUIP_CHANGE",
                        "设备变动申请",
                        "asset",
                        "asset.equipment_change",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        "EQUIP_CHANGE",
                        List.of(),
                        "/asset/changes/{id}"));
    }

    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "asset:equipment:list",
                        code(),
                        null,
                        "设备台账",
                        "/asset/equipments",
                        null,
                        "asset:equipment:view",
                        300),
                new ModuleMenuDef(
                        "asset:change:list",
                        code(),
                        null,
                        "变动申请",
                        "/asset/changes",
                        null,
                        "asset:change:view",
                        310),
                new ModuleMenuDef(
                        "asset:verify:list",
                        code(),
                        null,
                        "现场核对复核",
                        "/asset/verify-records",
                        null,
                        "asset:verify:review",
                        311),
                new ModuleMenuDef(
                        "asset:quality:report",
                        code(),
                        null,
                        "主数据完整度",
                        "/asset/quality",
                        null,
                        "asset:quality:view",
                        312),
                new ModuleMenuDef(
                        "asset:class:list",
                        code(),
                        null,
                        "分类与型号",
                        "/asset/classes",
                        null,
                        "asset:class:view",
                        313));
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        // 规格：B01 §5 设备变动审批流。
        return List.of(
                new ModuleRuleSetTypeDef(
                        "ASSET_CHANGE_FLOW",
                        "设备变动审批流",
                        "EQUIP_CHANGE",
                        List.of(
                                new ModuleRuleFactDef(
                                        "change.type",
                                        "变动类型",
                                        RuleFactType.DICT,
                                        null,
                                        "变动",
                                        null,
                                        null),
                                new ModuleRuleFactDef(
                                        "equipment.criticality",
                                        "设备关键性",
                                        RuleFactType.STRING,
                                        null,
                                        "设备",
                                        null,
                                        null),
                                new ModuleRuleFactDef(
                                        "equipment.specialEquipment",
                                        "是否特种设备",
                                        RuleFactType.BOOLEAN,
                                        null,
                                        "设备",
                                        null,
                                        null),
                                new ModuleRuleFactDef(
                                        "equipment.specialtyCode",
                                        "设备专业",
                                        RuleFactType.DICT,
                                        "SPECIALTY",
                                        "设备",
                                        null,
                                        null),
                                new ModuleRuleFactDef(
                                        "change.fromOwnerOrgId",
                                        "原属地",
                                        RuleFactType.ORG,
                                        null,
                                        "组织",
                                        null,
                                        null),
                                new ModuleRuleFactDef(
                                        "change.toOwnerOrgId",
                                        "目标属地",
                                        RuleFactType.ORG,
                                        null,
                                        "组织",
                                        null,
                                        null),
                                new ModuleRuleFactDef(
                                        "applicant.orgId",
                                        "申请人组织",
                                        RuleFactType.ORG,
                                        null,
                                        "组织",
                                        null,
                                        null)),
                        List.of(
                                new ModuleRuleOutputDef(
                                        "flowCode",
                                        "审批流编码",
                                        RuleOutputType.FLOW_CODE,
                                        true,
                                        null,
                                        false,
                                        null)),
                        Set.of(RuleHitPolicy.FIRST),
                        RuleHitPolicy.FIRST,
                        "规格：B01 §5"));
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of(
                new ModuleDictionaryTypeDef(
                        "ASSET_CATEGORY", "资产分类", false, true, null, List.of()));
    }

    public List<ModuleNotifyEventDef> notifyEvents() {
        return List.of(
                new ModuleNotifyEventDef(
                        "asset.run-event.inconsistent",
                        NotifyCategory.WARNING,
                        List.of(),
                        "EQUIPMENT",
                        false));
    }

    public List<ModuleJobDef> jobs() {
        return List.of(
                new ModuleJobDef(
                        "asset.quality-snapshot", "每天 05:00 Asia/Shanghai", "按装置和子类汇总主数据完整度", true),
                new ModuleJobDef(
                        "asset.runtime-daily", "每天 00:30 Asia/Shanghai", "按实物结算昨日运行时间和启动次数", true));
    }

    public List<ModuleExtensionDef> extensions() {
        return List.of();
    }

    public List<ModuleSyncDatasetDef> syncDatasets() {
        return List.of();
    }

    public String degradationNote() {
        return "资产与主数据模块不可关闭";
    }
}
