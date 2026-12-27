package com.plant.eam.hazard;

import com.plant.eam.common.module.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class HazardModuleDescriptor implements EamModule {
    public String code() { return "hazard"; }
    public String name() { return "隐患与风险"; }
    public Set<String> dependsOn() { return Set.of("asset","inspection","org","authz","config","audit","file","notify","rule","iam","lifecycle"); }
    public boolean toggleable() { return false; }
    public List<ModulePermissionDef> permissions() {
        return List.of(new ModulePermissionDef("hazard:hazard:view",code(),"查看隐患","ACTION",null,0),
                new ModulePermissionDef("hazard:hazard:report",code(),"实名上报隐患","ACTION",null,1));
    }
    public List<ModuleMenuDef> menus() {
        return List.of(new ModuleMenuDef("hazard:hazard:list",code(),null,"隐患核实","/hazard/hazards",null,"hazard:hazard:view",340),
                new ModuleMenuDef("hazard:hazard:new",code(),null,"随手拍与我的上报","/hazard/my-reports",null,"hazard:hazard:report",341));
    }
    public List<ModuleDocTypeDef> docTypes() {
        return List.of(new ModuleDocTypeDef("HAZARD","隐患",code(),"hazard.hazard",List.of("owner_org_id","resp_org_id"),
                null,null,"HAZARD",List.of("PHOTO"),"/hazard/hazards/{id}"));
    }
    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of(new ModuleDictionaryTypeDef("HAZARD_CATEGORY","隐患类别",true,true,null,List.of()),
                new ModuleDictionaryTypeDef("HAZARD_LEVEL","隐患级别",false,true,null,
                    List.of(new ModuleDictionaryItemDef("MAJOR","重大隐患",null,3,null,Map.of(),null))));
    }
    private ModuleRuleFactDef fact(String key,RuleFactType type) {
        return new ModuleRuleFactDef(key,key,type,null,name(),key,null);
    }
    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of(new ModuleRuleSetTypeDef("HAZARD_VERIFIER","隐患核实人","HAZARD",
                List.of(fact("hazard.source",RuleFactType.STRING),fact("hazard.suggestedLevel",RuleFactType.STRING),
                    fact("hazard.categoryCode",RuleFactType.STRING),fact("hazard.ownerOrgId",RuleFactType.ORG)),
                List.of(new ModuleRuleOutputDef("verifier","核实人",RuleOutputType.APPROVER_SPEC,true,null,false,null)),
                Set.of(RuleHitPolicy.FIRST),RuleHitPolicy.FIRST,"B08 §5，Q-110"),
                new ModuleRuleSetTypeDef("HAZARD_URGENT_LEVEL","紧急上报建议级别","HAZARD",
                List.of(fact("anomaly.phenomenonCode",RuleFactType.STRING),fact("equipment.criticality",RuleFactType.STRING)),
                List.of(new ModuleRuleOutputDef("suggestedLevel","建议级别",RuleOutputType.DICT,true,"HAZARD_LEVEL",false,null)),
                Set.of(RuleHitPolicy.FIRST),RuleHitPolicy.FIRST,"B08 §5"));
    }
    public List<ModuleNotifyEventDef> notifyEvents() {
        var vars=List.of(new ModuleNotifyVariableDef("ownerOrgId",RuleFactType.ORG,NotifyVariableSensitivity.BUSINESS));
        return List.of(new ModuleNotifyEventDef("hazard.hazard.reported",NotifyCategory.TODO,vars,"HAZARD",false),
                new ModuleNotifyEventDef("hazard.hazard.verified",NotifyCategory.TODO,vars,"HAZARD",false),
                new ModuleNotifyEventDef("hazard.hazard.rejected",NotifyCategory.WARNING,vars,"HAZARD",false));
    }
    public List<ModuleExtensionDef> extensions() { return List.of(); }
    public List<ModuleJobDef> jobs() { return List.of(); }
    public List<ModuleSyncDatasetDef> syncDatasets() {
        return List.of(new ModuleSyncDatasetDef("hazard.my-tasks",SyncDatasetKind.WINDOWED,"本人当前待核实单",
                Set.of("hazardId","version","no","status","foundAt"),Set.of("EX_PAD","EX_PHONE")));
    }
    public String degradationNote() { return "隐患初报不可关闭"; }
}
