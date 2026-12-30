package com.plant.eam.knowledge;

import com.plant.eam.common.module.*;
import java.util.*;

@org.springframework.stereotype.Component
class KnowledgeModule implements EamModule {
    public String code() {
        return "knowledge";
    }

    public String name() {
        return "知识库";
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
                "search",
                "asset");
    }

    public List<ModulePermissionDef> permissions() {
        return List.of(
                new ModulePermissionDef(
                        "knowledge:drawing:view", code(), "查阅图纸", "ACTION", null, 7),
                new ModulePermissionDef(
                        "knowledge:drawing:edit", code(), "图纸换版", "ACTION", null, 8),
                new ModulePermissionDef("knowledge:doc:edit", code(), "编写文档", "ACTION", null, 0),
                new ModulePermissionDef("knowledge:read:manage", code(), "制度宣贯", "ACTION", null, 1),
                new ModulePermissionDef(
                        "knowledge:regulation:edit", code(), "维护法规", "ACTION", null, 2),
                new ModulePermissionDef(
                        "knowledge:question:edit", code(), "维护题库", "ACTION", null, 3),
                new ModulePermissionDef(
                        "knowledge:training:edit", code(), "内部培训", "ACTION", null, 4),
                new ModulePermissionDef("knowledge:help:edit", code(), "帮助绑定", "ACTION", null, 5),
                new ModulePermissionDef(
                        "knowledge:config:edit", code(), "文档分类", "ACTION", null, 6));
    }

    public List<ModuleMenuDef> menus() {
        return List.of(
                new ModuleMenuDef(
                        "knowledge:doc:list",
                        code(),
                        null,
                        "资料与学习",
                        "/knowledge",
                        null,
                        null,
                        370));
    }

    public List<ModuleDocTypeDef> docTypes() {
        return List.of(
                new ModuleDocTypeDef(
                        "DRAWING",
                        "图纸",
                        code(),
                        "knowledge.drawing_version",
                        List.of("owner_org_id"),
                        "specialty_code",
                        "domain_code",
                        "DRAWING",
                        List.of(),
                        "/knowledge/drawings/{id}"),
                new ModuleDocTypeDef(
                        "KB_DOC",
                        "知识库",
                        code(),
                        "knowledge.document_version",
                        List.of(),
                        null,
                        null,
                        null,
                        List.of(),
                        "/knowledge/documents/{id}"));
    }

    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of(
                new ModuleRuleSetTypeDef(
                        "KB_DRAWING_FLOW",
                        "图纸审核",
                        "DRAWING",
                        List.of(
                                new ModuleRuleFactDef(
                                        "drawing.category",
                                        "图纸类别",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "类别",
                                        null),
                                new ModuleRuleFactDef(
                                        "equipment.specialtyCode",
                                        "设备专业",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "图纸版本关联设备的专业编码",
                                        null),
                                new ModuleRuleFactDef(
                                        "drawing.unitId",
                                        "装置",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "装置",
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
                        "B12 §2.5"),
                new ModuleRuleSetTypeDef(
                        "KB_PUBLISH_FLOW",
                        "知识库审批",
                        "KB_DOC",
                        List.of(
                                new ModuleRuleFactDef(
                                        "doc.categoryCode",
                                        "类别",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "类别",
                                        null),
                                new ModuleRuleFactDef(
                                        "doc.ownerOrgId",
                                        "编制单位",
                                        RuleFactType.ORG,
                                        null,
                                        name(),
                                        "编制单位",
                                        null),
                                new ModuleRuleFactDef(
                                        "action",
                                        "动作",
                                        RuleFactType.STRING,
                                        null,
                                        name(),
                                        "动作",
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
                        "B12 §4"));
    }

    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of(
                new ModuleDictionaryTypeDef(
                        "QUESTION_CATEGORY",
                        "考试题目类别",
                        false,
                        true,
                        null,
                        List.of(
                                new ModuleDictionaryItemDef(
                                        "SAFETY_GENERAL", "安全通用", null, 0, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "SITE_RULES", "厂区规定", null, 1, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "PERMIT", "特殊作业", null, 2, null, null, null),
                                new ModuleDictionaryItemDef(
                                        "EMERGENCY", "应急处置", null, 3, null, null, null))));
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
