package com.plant.eam.report;

import com.plant.eam.common.module.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class ReportModuleDescriptor implements EamModule {
    public String code(){return "report";}
    public String name(){return "报表";}
    public boolean toggleable(){return false;}
    public Set<String> dependsOn(){return Set.of("iam","authz","org","audit","config");}
    public List<ModulePermissionDef> permissions(){
        return List.of(new ModulePermissionDef("report:kpi:view",code(),"指标试算","ACTION",null,0),
                new ModulePermissionDef("report:manual:fill",code(),"手工补录","ACTION",null,1),
                new ModulePermissionDef("report:monthly:view",code(),"两率明细","ACTION",null,2));
    }
    public List<ModuleMenuDef> menus(){
        return List.of(new ModuleMenuDef("report:kpi:list",code(),null,name(),"/report",null,null,420));
    }
    public List<ModuleDocTypeDef> docTypes(){
        return List.of(new ModuleDocTypeDef("REPORT",name(),code(),"report.manual_fill",
            List.of("owner_org_id"),"specialty_code","domain_code",null,List.of(),"/report/{id}"));
    }
    public List<ModuleDictionaryTypeDef> dictionaryTypes(){return List.of();}
    public List<ModuleRuleSetTypeDef> ruleSetTypes(){return List.of();}
    public List<ModuleNotifyEventDef> notifyEvents(){return List.of();}
    public List<ModuleJobDef> jobs(){return List.of();}
    public List<ModuleExtensionDef> extensions(){return List.of();}
    public List<ModuleSyncDatasetDef> syncDatasets(){return List.of();}
    public String degradationNote(){return "缺少原始依据时标为待核";}
}
