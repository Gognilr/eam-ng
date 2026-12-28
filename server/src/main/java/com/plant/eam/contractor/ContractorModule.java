package com.plant.eam.contractor;

import com.plant.eam.common.module.*;
import java.util.*;

@org.springframework.stereotype.Component
class ContractorModule implements EamModule {
    public String code() { return "contractor"; }
    public String name() { return "外来人员与入厂"; }
    public boolean toggleable() { return false; }
    public Set<String> dependsOn() { return Set.of("org","authz","iam","file","approval","rule","audit","config","notify","lifecycle","knowledge"); }
    public List<ModulePermissionDef> permissions() {
        return List.of(new ModulePermissionDef("contractor:company:view",code(),"查看单位名录","ACTION",null,0),
                new ModulePermissionDef("contractor:company:edit",code(),"维护准入","ACTION",null,1),
                new ModulePermissionDef("contractor:person:view",code(),"查看人员","ACTION",null,2),
                new ModulePermissionDef("contractor:person:edit",code(),"建档与证照","ACTION",null,3),
                new ModulePermissionDef("contractor:pii:reveal",code(),"显示身份证号","ACTION",null,4),
                new ModulePermissionDef("contractor:blacklist:edit",code(),"管理限制","ACTION",null,5),
                new ModulePermissionDef("contractor:exam:view",code(),"查看考试","ACTION",null,6),
                new ModulePermissionDef("contractor:exam:edit",code(),"考试配置","ACTION",null,7),
                new ModulePermissionDef("contractor:exam:proctor",code(),"监考","ACTION",null,8));
    }
    public List<ModuleMenuDef> menus() {
        return List.of(new ModuleMenuDef("contractor:company:list",code(),null,"承包商准入","/contractor",null,"contractor:company:view",380),
                new ModuleMenuDef("contractor:training:list",code(),null,"培训与考试","/contractor/training",null,"contractor:exam:view",381));
    }
    public List<ModuleDocTypeDef> docTypes() {
        return List.of(new ModuleDocTypeDef("CONTRACTOR_ADMISSION","外来人员与入厂",code(),"contractor.company_admission",List.of(),null,null,null,
                List.of(),"/contractor/admissions/{id}"),
                new ModuleDocTypeDef("CONTRACTOR_COMPANY","单位档案",code(),"contractor.company",
                    List.of("owner_org_id"),"specialty_code",null,null,List.of(),"/contractor/companies/{id}"));
    }
    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of(new ModuleRuleSetTypeDef("CTR_ADMISSION_FLOW","外来人员与入厂审批","CONTRACTOR_ADMISSION",
                List.of(new ModuleRuleFactDef("admission.kind","审核类型",RuleFactType.STRING,null,name(),"审核类型",null),
                new ModuleRuleFactDef("company.tags","单位标签",RuleFactType.STRING,null,name(),"单位标签",null)),
                List.of(new ModuleRuleOutputDef("flowCode","审批流",RuleOutputType.FLOW_CODE,true,null,false,null)),
                Set.of(RuleHitPolicy.FIRST),RuleHitPolicy.FIRST,"B07 §5"),
                new ModuleRuleSetTypeDef("CTR_VIOLATION_ACTION","违章处置","CONTRACTOR_COMPANY",
                List.of(new ModuleRuleFactDef("person.periodPoints","个人年度分",RuleFactType.INTEGER,null,name(),"个人年度分",null),
                new ModuleRuleFactDef("company.periodPoints","单位年度分",RuleFactType.INTEGER,null,name(),"单位年度分",null)),
                List.of(new ModuleRuleOutputDef("action","处置",RuleOutputType.STRING,true,null,true,null),
                        new ModuleRuleOutputDef("target","对象",RuleOutputType.STRING,true,null,true,null)),
                Set.of(RuleHitPolicy.MERGE),RuleHitPolicy.MERGE,"B07 §5"));
    }
    public List<ModuleDictionaryTypeDef> dictionaryTypes() {
        return List.of(new ModuleDictionaryTypeDef("COMPANY_CERT","单位资质",false,true,null,List.of(
                new ModuleDictionaryItemDef("BUSINESS_LICENSE","营业执照",null,0,null,null,null),
                new ModuleDictionaryItemDef("SAFETY_LICENSE","安全生产许可证",null,1,null,null,null),
                new ModuleDictionaryItemDef("QUALIFICATION","资质证书",null,2,null,null,null),
                new ModuleDictionaryItemDef("SE_LICENSE","特种设备安装改造维修许可",null,3,null,null,null),
                new ModuleDictionaryItemDef("HSE_AGREEMENT","安全管理协议",null,4,null,null,null))));
    }
    public List<ModuleNotifyEventDef> notifyEvents() { return List.of(); }
    public List<ModuleJobDef> jobs() { return List.of(); }
    public List<ModuleExtensionDef> extensions() { return List.of(); }
    public List<ModuleSyncDatasetDef> syncDatasets() { return List.of(); }
    public String degradationNote() { return "资格或来源无法核实时停止办理"; }
}
