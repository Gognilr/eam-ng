package com.plant.eam.specialty;

import com.plant.eam.common.module.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class SpecialtyModuleDescriptor implements EamModule {
    public String code(){return "specialty";}
    public String name(){return "专业管理";}
    public boolean toggleable(){return false;}
    public Set<String> dependsOn(){return Set.of("iam","authz","org","asset","pm","inspection","maint","audit","file","config","schedule","notify","print");}
    public List<ModulePermissionDef> permissions(){
        return List.of(new ModulePermissionDef("specialty:compliance:view",code(),"查看合规","ACTION",null,0),
                new ModulePermissionDef("specialty:compliance:edit",code(),"编制项目","ACTION",null,1),
                new ModulePermissionDef("specialty:compliance:execute",code(),"执行检验","ACTION",null,2),
                new ModulePermissionDef("specialty:se:view",code(),"台账导出","ACTION",null,3),
                new ModulePermissionDef("specialty:se:config",code(),"配置周期","ACTION",null,4),
                new ModulePermissionDef("specialty:se:manage",code(),"年度自检","ACTION",null,5),
                new ModulePermissionDef("specialty:meter:view",code(),"查看计量","ACTION",null,6),
                new ModulePermissionDef("specialty:meter:edit",code(),"计量送检","ACTION",null,7),
                new ModulePermissionDef("specialty:rad:edit",code(),"登记源位置","ACTION",null,8));
    }
    public List<ModuleMenuDef> menus(){
        return List.of(new ModuleMenuDef("specialty:compliance:list",code(),null,name(),"/specialty",null,null,410));
    }
    public List<ModuleDocTypeDef> docTypes(){
        return List.of(new ModuleDocTypeDef("COMPLIANCE",name(),code(),"specialty.compliance_task",
            List.of("owner_org_id"),"specialty_code","domain_code",null,List.of("COMPLIANCE_REPORT"),"/specialty/{id}"));
    }
    public List<ModuleDictionaryTypeDef> dictionaryTypes(){return List.of(new ModuleDictionaryTypeDef("SE_CATALOG","特种设备种类",true,true,null,List.of()),
                new ModuleDictionaryTypeDef("COMPLIANCE_CONCLUSION","检验检测结论",false,true,null,List.of(
                    new ModuleDictionaryItemDef("PASS","合格",null,0,null,null,null),
                    new ModuleDictionaryItemDef("CONDITIONAL","有条件使用",null,1,null,null,null),
                    new ModuleDictionaryItemDef("FAIL","不合格",null,2,null,null,null))));}
    public List<ModuleRuleSetTypeDef> ruleSetTypes(){return List.of();}
    public List<ModuleNotifyEventDef> notifyEvents(){return List.of(new ModuleNotifyEventDef("specialty.compliance.due",NotifyCategory.DUE,List.of(),"COMPLIANCE",true),
                new ModuleNotifyEventDef("specialty.compliance.overdue",NotifyCategory.WARNING,List.of(),"COMPLIANCE",false));}
    public List<ModuleJobDef> jobs(){return List.of(new ModuleJobDef("specialty.compliance-remind","每天 07:00","合规到期与停机待办",true));}
    public List<ModuleExtensionDef> extensions(){return List.of();}
    public List<ModuleSyncDatasetDef> syncDatasets(){return List.of();}
    public String degradationNote(){return "缺少原始依据时标为待核";}
}
