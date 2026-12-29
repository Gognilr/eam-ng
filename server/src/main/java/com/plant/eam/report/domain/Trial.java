package com.plant.eam.report.domain;

import com.plant.eam.common.security.*;
import com.plant.eam.report.api.TrialApi.*;
import java.util.*;
import java.util.function.*;
import java.math.*;

/** B13 §2、19 §2。先按事实键排重，保留原始量，到最后一步才舍入。 */
public final class Trial {
    private static final BigDecimal ZERO=BigDecimal.ZERO, ONE=BigDecimal.ONE;
    private static final Set<String> REGISTERED=Set.of("RUNNING","STANDBY","UNDER_REPAIR","OUTSOURCED","IDLE");
    private final List<Metric> metrics=new ArrayList<>();
    private final Collection<Fact> facts;
    private Trial(List<Fact> source){
        var unique=new LinkedHashMap<String,Fact>();
        for(var row:source)unique.putIfAbsent(row.key(),row);
        facts=unique.values();
    }
    public static boolean visible(ScopeFilter scope,Fact f){
        return scope.includesDocument(null,new DocumentScope(Set.of(f.owner()),f.specialty(),f.domain(),true,true,true),false);
    }
    public static List<Metric> compute(List<Fact> rows){return new Trial(rows).calculate();}
    private List<Fact> rows(String kind){
        return facts.stream().filter(f->kind.equals(f.kind())).toList();
    }
    private void add(String code,String title,String formula,String unit,List<Contribution> entries,boolean count,String caveat){
        var top=ZERO;
        var base=count?ONE:ZERO;
        boolean gap=false;
        for(var line:entries){
            if(line.numerator()==null||line.denominator()==null)gap=true;
            if(line.numerator()!=null)top=top.add(line.numerator());
            if(line.denominator()!=null)base=base.add(line.denominator());
        }
        String problem=entries.isEmpty()?"无记录":gap?"缺少原始量":base.signum()==0?"分母为零":"";
        var scale=switch(unit){case "%"->100;case "‰"->1000;default->1;};
        BigDecimal value=problem.isEmpty()?top.multiply(BigDecimal.valueOf(scale)).divide(base,6,RoundingMode.HALF_UP):null;
        metrics.add(new Metric(code,title,formula,unit,top,base,value,problem.isEmpty()?caveat:problem+" "+caveat,List.copyOf(entries)));
    }
    private static Contribution line(Fact f,BigDecimal top,BigDecimal base,String note){
        return new Contribution(f.key(),top,base,note);
    }
    private static BigDecimal bool(boolean b){return b?ONE:ZERO;}
    private void rate(String code,String title,String formula,List<Fact> set,Predicate<Fact> include,
            Function<Fact,BigDecimal> value,String note){
        add(code,title,formula,"%",set.stream().map(f->include.test(f)?line(f,value.apply(f),ONE,"参与")
                :line(f,ZERO,ZERO,"不在分母")).toList(),false,note);
    }
    private void count(String code,String title,String kind,String unit){
        add(code,title,"独立来源数",unit,rows(kind).stream().map(f->line(f,ONE,ZERO,"按源号去重")).toList(),true,"");
    }
    private void leak(String kind,String title){
        var parts=new ArrayList<Contribution>();
        for(var f:rows("SEAL"))if(kind.equals(f.state()))parts.add(line(f,ZERO,f.amount(),"登记点数"));
        boolean observed=false;
        for(var f:rows("LEAK")){
            if("REVIEW".equals(f.state()))parts.add(line(f,null,ZERO,"时间待核"));
            if(kind.equals(f.state())){parts.add(line(f,f.amount(),ZERO,"观察累计，不能认定唯一物理点"));observed=true;}
        }
        if(!observed)parts.replaceAll(c->new Contribution(c.source(),null,c.denominator(),"缺少对应观察"));
        add("LEAK_RATE_"+kind,title,"观察累计 / 同类密封点","‰",parts,false,"重复点与换装待核");
    }
    private void reliability(String code,String title,String kind){
        var parts=new ArrayList<Contribution>();
        var periods=rows(kind);
        for(var f:periods){
            boolean valid=!"REVIEW".equals(f.state());
            parts.add(line(f,!valid?null:"DOWNTIME".equals(kind)?f.amount().divide(BigDecimal.valueOf(60),12,RoundingMode.HALF_UP)
                    :f.amount(),ZERO,valid?"原始时段":"待核"));
        }
        for(var f:rows("FAILURE"))parts.add(line(f,periods.isEmpty()?null:ZERO,f.amount(),"工单创建时故障标记"));
        add(code,title,title+" / 故障单数","h",parts,false,"未合并跨单及重叠区间");
    }
    private List<Metric> calculate(){
        var machines=rows("EQUIPMENT");
        rate("EQ_GOOD_RATE_NEW","设备完好率 · 新","完好在册 / 在册",machines,f->REGISTERED.contains(f.state()),
                f->bool("GOOD".equals(f.detail())),"当前实物截面");
        rate("EQ_GOOD_RATE_OLD","设备完好率 · 旧","运行 / 总台数",machines,f->true,
                f->bool("RUNNING".equals(f.state())),"含封存及报废的总台数试算");
        leak("STATIC","静密封泄漏率");leak("DYNAMIC","动密封泄漏率");
        count("EQUIPMENT_COUNT","设备","EQUIPMENT","台");
        add("MAINT_COST","维修费用","每张结案工单末次完工核定总额","元",rows("COST").stream()
            .map(f->line(f,f.amount(),ZERO,"完工原件，不重复加含料费用")).toList(),true,"按结案月列示，项目排重另核");
        count("WO_COUNT","工单","WO","张");
        count("ACCEPTANCE_ROUNDS","验收轮次","ROUND","轮");
        count("PART_LINES","用料原行","PART","行");
        count("ANOMALIES","异常","ANOMALY","条");
        count("UNPLANNED_SHUTDOWN_COUNT","装置停车","SHUTDOWN","次");
        add("FAILURE_COUNT","故障单","创建时计入标记求和","次",rows("FAILURE").stream()
            .map(f->line(f,f.amount(),ZERO,"按工单原标记")).toList(),true,"未推断事件归并");
        add("FAILURE_DOWNTIME","故障停机","逐条实际区间","min",rows("DOWNTIME").stream()
            .map(f->line(f,f.amount(),ZERO,"实际记录")).toList(),true,"不推定装置停车或等待原因");
        reliability("MTBF","运行小时","RUNTIME");reliability("MTTR","故障停机小时","DOWNTIME");
        rate("WO_RESPONSE_ON_TIME_RATE","工单响应","按期响应 / 有判断工单",rows("RESPONSE"),f->f.amount()!=null,Fact::amount,"未判定另列");
        rate("WO_FINISH_ON_TIME_RATE","工单完成","按期完成 / 有判断工单",rows("FINISH"),f->f.amount()!=null,Fact::amount,"未判定另列");
        var failureIds=new HashSet<UUID>();
        for(var f:rows("FAILURE"))if(ONE.equals(f.amount()))failureIds.add(f.id());
        rate("REWORK_RATE","返修率","返修单 / 已关闭故障单",rows("REWORK"),
            f->"CLOSED".equals(f.state())&&failureIds.contains(f.id()),
            Fact::amount,"按原返修标记");
        rate("PLANNED_MAINT_RATIO","计划维修占比","预防与计划 / 全部维修",rows("WO"),f->true,
            f->bool(Set.of("PM","PLANNED").contains(f.detail())),"按工单类型");
        for(var type:List.of("SE_INSPECTION","SV_CALIBRATION","METER_VERIFY","SE_SELF_CHECK","INST_CALIBRATION","RD_REPLACE")){
            String code=switch(type){case "SE_INSPECTION"->"SE";case "SV_CALIBRATION"->"SV";case "METER_VERIFY"->"METER";default->type;};
            String name=switch(type){case "SE_INSPECTION"->"特种检验";case "SV_CALIBRATION"->"安全阀";
                case "METER_VERIFY"->"计量";case "SE_SELF_CHECK"->"年度自检";case "RD_REPLACE"->"爆破片";default->"在线仪表";};
            rate(code+"_ON_TIME_RATE",name+"按期率","按期 / 应检任务",rows("COMPLIANCE").stream().filter(f->type.equals(f.detail())).toList(),
                    f->!"CANCELLED".equals(f.state()),f->"DONE".equals(f.state())?f.amount():ZERO,"复查不增加应检数");
        }
        for(var type:List.of("PM_DUE","PM_ITEM")){
            boolean pm="PM_DUE".equals(type);
            rate(pm?"PM_ON_TIME_RATE":"PLAN_COMPLETION_RATE",pm?"维护按期率":"计划完成率","按期 / 应完成项",rows(type),
                f->!Set.of("CANCELLED","SPLIT").contains(f.state())&&(!pm||"PM_ITEM".equals(f.detail())),
                f->"DONE".equals(f.state())?f.amount():ZERO,"按到期项核对");
        }
        var assessed=rows("ASSESSMENT").stream().collect(java.util.stream.Collectors.groupingBy(Fact::parent));
        for(boolean miss:List.of(false,true)){
            rate(miss?"INSP_MISS_RATE":"INSP_COMPLETION_RATE",miss?"漏检率":"巡检完成率","按原始任务及判定",rows("INSP_TASK"),
                f->f.detail()==null,f->{
                    var checks=assessed.getOrDefault(f.id(),List.of());
                    if(checks.isEmpty()||checks.stream().anyMatch(c->ONE.equals(c.amount())))return null;
                    return bool(checks.stream().anyMatch(c->miss=="MISSED".equals(c.state())));
                },"迟传与原漏检分别留存");
        }
        return List.copyOf(metrics);
    }
}
