package com.plant.eam.asset;

import com.plant.eam.common.module.*;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 已实现资产能力及范围归属；不预注册尚未实现的动作或同步提供方。 */
@Component
class AssetModuleDescriptor implements EamModule {
    public String code() {
        return "asset";
    }

    public String name() {
        return "资产与主数据";
    }

    public Set<String> dependsOn() {
        return Set.of("org", "authz", "audit", "lifecycle", "attr", "config", "file");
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
                        "asset:change:apply", "asset", "发起及撤销设备变动申请", "ACTION", null, 13));
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of(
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
        return List.of();
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of();
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of();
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
        return "资产与主数据模块不可关闭";
    }
}
