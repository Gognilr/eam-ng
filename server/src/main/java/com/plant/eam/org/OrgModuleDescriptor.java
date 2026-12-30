package com.plant.eam.org;

import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleDictionaryItemDef;
import com.plant.eam.common.module.ModuleDictionaryTypeDef;
import com.plant.eam.common.module.ModuleDocTypeDef;
import com.plant.eam.common.module.ModuleExtensionDef;
import com.plant.eam.common.module.ModuleJobDef;
import com.plant.eam.common.module.ModuleMenuDef;
import com.plant.eam.common.module.ModuleNotifyEventDef;
import com.plant.eam.common.module.ModuleNotifyVariableDef;
import com.plant.eam.common.module.ModulePermissionDef;
import com.plant.eam.common.module.ModuleRuleSetTypeDef;
import com.plant.eam.common.module.ModuleSyncDatasetDef;
import com.plant.eam.common.module.NotifyCategory;
import com.plant.eam.common.module.NotifyVariableSensitivity;
import com.plant.eam.common.module.RuleFactType;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 组织与人员模块声明其已实现的权限目录。 */
@Component
class OrgModuleDescriptor implements EamModule {

    @Override
    public String code() {
        return "org";
    }

    @Override
    public String name() {
        return "组织与人员";
    }

    @Override
    public Set<String> dependsOn() {
        return Set.of("config", "audit");
    }

    @Override
    public boolean toggleable() {
        return false;
    }

    @Override
    public List<ModulePermissionDef> permissions() {
        return List.of(
                permission("sys:org:view", "查看组织"),
                permission("sys:org:edit", "维护组织"),
                permission("sys:person:view", "查看人员"),
                permission("sys:person:edit", "维护人员"),
                permission("sys:qual:view", "查看资格授权"),
                permission("sys:qual:edit", "维护资格授权"));
    }

    @Override
    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "org:person:list",
                        "org",
                        null,
                        "人员任职与资格",
                        "/org/appointments",
                        null,
                        "sys:person:view",
                        105));
    }

    @Override
    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of();
    }

    @Override
    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of(
                new ModuleDictionaryTypeDef(
                        "SPECIALTY",
                        "专业",
                        false,
                        true,
                        null,
                        List.of(
                                new ModuleDictionaryItemDef(
                                        "MECH", "机械（动设备）", null, 0, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "STATIC", "静设备", null, 1, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "ELEC", "电气", null, 2, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "INST", "仪表", null, 3, null, null, null))));
    }

    @Override
    public List<ModuleNotifyEventDef> notifyEvents() {
        return List.of(
                new ModuleNotifyEventDef(
                        "org.qualification.expiring",
                        NotifyCategory.DUE,
                        List.of(
                                new ModuleNotifyVariableDef(
                                        "qualificationId",
                                        RuleFactType.STRING,
                                        NotifyVariableSensitivity.BUSINESS),
                                new ModuleNotifyVariableDef(
                                        "personId",
                                        RuleFactType.PERSON,
                                        NotifyVariableSensitivity.BUSINESS),
                                new ModuleNotifyVariableDef(
                                        "qualificationTypeCode",
                                        RuleFactType.STRING,
                                        NotifyVariableSensitivity.BUSINESS),
                                new ModuleNotifyVariableDef(
                                        "validTo",
                                        RuleFactType.DATE,
                                        NotifyVariableSensitivity.BUSINESS),
                                new ModuleNotifyVariableDef(
                                        "dueDate",
                                        RuleFactType.DATE,
                                        NotifyVariableSensitivity.BUSINESS)),
                        "ORG_PERSON_QUAL",
                        true));
    }

    @Override
    public List<ModuleDocTypeDef> docTypes() {
        return List.of(
                new ModuleDocTypeDef(
                        "ORG_UNIT",
                        "组织引用",
                        "org",
                        "sys.org_unit",
                        List.of("id"),
                        null,
                        null,
                        null,
                        List.of(),
                        null));
    }

    @Override
    public List<ModuleJobDef> jobs() {
        return List.of(
                new ModuleJobDef(
                        "org.qualification-expiry",
                        "每天 01:00 Asia/Shanghai",
                        "更新过期资格并发布到期提醒事件",
                        true));
    }

    @Override
    public List<ModuleExtensionDef> extensions() {
        return List.of();
    }

    @Override
    public List<ModuleSyncDatasetDef> syncDatasets() {
        return List.of();
    }

    @Override
    public String degradationNote() {
        return "组织与人员模块不可关闭";
    }

    private ModulePermissionDef permission(String code, String name) {
        return new ModulePermissionDef(code, "org", name, "ACTION", null, 0);
    }
}
