package com.plant.eam.report.app;

import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.config.api.*;
import java.time.*;
import java.util.*;
import java.math.BigDecimal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;
import com.plant.eam.report.api.TrialApi;
import com.plant.eam.report.api.TrialApi.*;
import com.plant.eam.report.domain.Trial;
import java.util.function.Predicate;

@Service
@Transactional
@NoDataScope(reason="原件按组织、专业、域及实物复核，后台限已绑定来源")
public class TrialService implements TrialApi {
    private final JdbcTemplate db;
    private final CurrentUserApi current;
    private final PermissionApi rights;
    private final UserScopeApi scopes;
    private final DataScopeChecker access;
    private final AuditApi audit;
    private final Clock clock;
    private final ObjectMapper json;
    private final UserQueryApi users;
    private final OrgQueryApi org;
    public TrialService(JdbcTemplate db,CurrentUserApi current,PermissionApi rights,UserScopeApi scopes,DataScopeChecker access,AuditApi audit,Clock clock,ObjectMapper json,UserQueryApi users,OrgQueryApi org) {
        this.db=db;
        this.current=current;
        this.rights=rights;
        this.scopes=scopes;
        this.access=access;
        this.audit=audit;
        this.clock=clock;
        this.json=json;
        this.users=users;
        this.org=org;
    }

    private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    private static BizException denied(){return new BizException(CommonErrors.ACCESS_DENIED);}
    private static BizException conflict(){return new BizException(CommonErrors.VERSION_CONFLICT);}
    private static void require(boolean ok){if(!ok)throw new BizException(CommonErrors.BAD_REQUEST);}
    public String docType(){return "REPORT";}
    private UUID actor(String right){
        var u=current.current();
        if(u.mustChangePassword()||u.deviceId()!=null||u.personId()==null||u.orgUnitId()==null
            ||!rights.has(u.id(),"report:"+right)||users.user(u.id()).filter(UserRef::active)
                .filter(r->u.personId().equals(r.personId())&&u.orgUnitId().equals(r.orgUnitId())&&r.restrictedOrgId()==null).isEmpty()
            ||!"ACTIVE".equals(org.person(u.personId()).status())||!org.currentPostOrgUnitIds(u.personId()).contains(u.orgUnitId()))
            throw denied();
        return u.id();
    }
    private void check(UUID who,UUID owner,String spec,String domain,boolean write){
        if(owner==null||spec==null||domain==null||!scopes.scopeOf(who,docType(),write).includesDocument(null,
                new DocumentScope(Set.of(owner),spec,domain,true,true,true),write))throw new BizException(CommonErrors.NOT_FOUND);
    }
    private static final String SOURCE="""
        select * from report.v_trial_source v where occurred<? and received<=?
        and (occurred>=? or kind in ('EQUIPMENT','SEAL') or case when kind='INSTALL'
            then (detail is null or cast(detail as timestamptz)>?) else false end)
        and (cast(? as uuid) is null or owner_org_id=?) and (cast(? as uuid) is null or unit_id=?)
        and (cast(? as text) is null or specialty_code=?) and (cast(? as text) is null or domain_code=?)
        and (cast(? as uuid) is null or equipment_id=?)
        and exists(select 1 from jsonb_to_recordset(cast(? as jsonb))
          as g(all_organizations boolean,org_ids jsonb,all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
          where (g.all_organizations or jsonb_exists(g.org_ids,cast(owner_org_id as text)))
          and (g.all_specialties or jsonb_exists(g.specialty_codes,specialty_code))
          and (g.all_domains or jsonb_exists(g.domain_codes,domain_code)))
        order by occurred,kind,source_id
        """;
    private record Source(Fact fact,String type,UUID doc,String permission,UUID location){}
    private record Ref(String type,UUID id){}
    public Calculation calculate(LocalDate month,UUID owner,UUID unit,String specialty,String domain,UUID equipment){
        var who=actor("kpi:view");
        require(month.getDayOfMonth()==1);
        var cutoff=OffsetDateTime.now(clock.withZone(ZONE));
        var begin=month.atStartOfDay(ZONE).toOffsetDateTime();
        var end=month.plusMonths(1).atStartOfDay(ZONE).toOffsetDateTime();
        require(!begin.isAfter(cutoff));
        boolean historic=!end.isAfter(cutoff);
        var scope=scopes.scopeOf(who,docType(),false);
        var missing=new LinkedHashSet<String>();
        if(historic)missing.add("未取得历史月末技术状况和密封点分母，不使用当前台账代替");
        missing.add("仅试算可读原件。迟传按发生月列示，未认定装置停车、跨工单归并和补录替代");
        var rows=db.query(SOURCE,(r,n)->new Source(new Fact(r.getString("kind"),r.getObject("source_id",UUID.class),
            r.getObject("equipment_id",UUID.class),r.getObject("owner_org_id",UUID.class),r.getObject("unit_id",UUID.class),
            r.getString("specialty_code"),r.getString("domain_code"),r.getString("state"),r.getString("detail"),
            r.getBigDecimal("amount"),r.getObject("occurred",OffsetDateTime.class),r.getObject("received",OffsetDateTime.class),
            r.getString("reference"),r.getObject("parent_id",UUID.class)),r.getString("doc_type"),r.getObject("doc_id",UUID.class),
            r.getString("permission"),r.getObject("location_id",UUID.class)),end,cutoff,begin,begin,owner,owner,unit,unit,
            specialty,specialty,domain,domain,equipment,equipment,scope.scopeGrantsJson());
        var facts=new LinkedHashMap<String,Fact>();
        var permissions=new HashMap<String,Boolean>();
        Predicate<String> has=k->permissions.computeIfAbsent(k,p->rights.has(who,p));
        var visible=new HashMap<Ref,Boolean>();
        Predicate<Ref> read=k->visible.computeIfAbsent(k,v->access.canRead(v.type(),v.id()));
        for(var row:rows){
            var f=row.fact();
            if(historic&&Set.of("EQUIPMENT","SEAL").contains(f.kind()))continue;
            if(!Trial.visible(scope,f)||!has.test(row.permission())||!read.test(new Ref(row.type(),row.doc())))continue;
            if("WO".equals(row.type())&&!has.test("maint:wo:view"))continue;
            if(f.equipment()!=null&&(!has.test("asset:equipment:view")||!read.test(new Ref("EQUIPMENT",f.equipment()))))continue;
            if(row.location()!=null&&(!has.test("asset:location:view")||!read.test(new Ref("ASSET_LOCATION",row.location()))))continue;
            if(Set.of("PART","RETURN").contains(f.kind())&&!has.test("maint:wo:cost"))continue;
            if("METER_VERIFY".equals(f.detail())&&!has.test("specialty:meter:view"))continue;
            if(f.kind().startsWith("PM_")&&f.parent()!=null&&(!has.test("maint:wo:view")||!read.test(new Ref("WO",f.parent()))))continue;
            if(f.received()!=null&&!f.received().isBefore(end))missing.add("存在跨月迟传或重算，查看发生与入库时刻");
            facts.putIfAbsent(f.key(),f);
        }
        var manual=unit==null&&equipment==null&&owner!=null&&specialty!=null&&domain!=null
                ?manual(month,owner,specialty,domain):List.<ManualEntry>of();
        var metrics=new ArrayList<>(Trial.compute(new ArrayList<>(facts.values())));
        for(var v:manual){
            var input=v.input();
            if(!input.kind().startsWith("INST_"))continue;
            var fact=new Fact("MANUAL",v.id(),null,owner,null,specialty,domain,"MANUAL",input.kind(),input.numerator(),
                begin,v.recorded(),"补录 v"+v.version(),null);
            facts.put(fact.key(),fact);
            var value=input.denominator().signum()==0?null:input.numerator().multiply(BigDecimal.valueOf(100))
                .divide(input.denominator(),6,java.math.RoundingMode.HALF_UP);
            metrics.add(new Metric(input.kind(),input.kind().equals("INST_USAGE_RATE")?"仪表使用率":"仪表控制率",
                    "补录分子 / 补录分母","%",input.numerator(),input.denominator(),value,value==null?"分母为零":"人工补录",
                    List.of(new Contribution(fact.key(),input.numerator(),input.denominator(),"人工补录"))));
        }
        if(!who.equals(actor("kpi:view")))throw denied();
        return new Calculation("B13-19/TRIAL-1",month,cutoff,metrics,facts,manual,List.copyOf(missing),false);
    }
    private void mutex(LocalDate month,UUID owner,String spec,String domain){
        db.query("select pg_advisory_xact_lock(hashtextextended(?,0))",r->{},
            "report/"+month+"/"+owner+"/"+spec+"/"+domain);
    }
    private static org.springframework.jdbc.core.RowMapper<ManualEntry> mapper(ObjectMapper json){
        return (r,n)->new ManualEntry(r.getObject("id",UUID.class),r.getInt("version"),r.getObject("created_by",UUID.class),
            r.getObject("created_at",OffsetDateTime.class),r.getBoolean("locked"),json.readValue(r.getString("request"),ManualInput.class));
    }
    public List<ManualEntry> manual(LocalDate month,UUID owner,String specialty,String domain){
        check(actor("kpi:view"),owner,specialty,domain,false);
        return db.query("""
            select distinct on(kind) * from report.manual_fill where month=? and owner_org_id=? and specialty_code=? and domain_code=?
            order by kind,version desc
            """,mapper(json),month,owner,specialty,domain);
    }
    public ManualEntry fill(ManualInput input){
        var who=actor("manual:fill");
        check(who,input.owner(),input.specialty(),input.domain(),true);
        require(input.month().getDayOfMonth()==1&&!"".equals(input.reason().trim()));
        require("ACTIVE".equals(org.unit(input.owner()).status()));
        if(input.kind().equals("TWO_RATES_NOTE"))require(input.numerator()==null&&input.denominator()==null);
        else require(Set.of("INST_USAGE_RATE","INST_CONTROL_RATE").contains(input.kind())
            &&input.numerator()!=null&&input.denominator()!=null&&input.numerator().compareTo(input.denominator())<=0
            &&input.numerator().stripTrailingZeros().scale()<=0&&input.denominator().stripTrailingZeros().scale()<=0);
        mutex(input.month(),input.owner(),input.specialty(),input.domain());
        var old=db.query("select * from report.manual_fill where op_id=? and created_by=? and request=cast(? as jsonb)",
            mapper(json),input.operation(),who,json.writeValueAsString(input));
        if(!old.isEmpty())return old.getFirst();
        var latest=manual(input.month(),input.owner(),input.specialty(),input.domain());
        if(latest.stream().anyMatch(ManualEntry::locked)||latest.stream().filter(v->v.input().kind().equals(input.kind()))
            .map(ManualEntry::version).findFirst().orElse(0)!=input.version())throw conflict();
        var now=OffsetDateTime.now(clock);
        var result=db.query("""
            insert into report.manual_fill(created_at,created_by,updated_at,updated_by,version,owner_org_id,specialty_code,
            domain_code,month,kind,numerator,denominator,reason,op_id,request) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,cast(? as jsonb))
            on conflict do nothing returning *
            """,mapper(json),now,who,now,who,input.version()+1,input.owner(),input.specialty(),input.domain(),
            input.month(),input.kind(),input.numerator(),input.denominator(),input.reason(),input.operation(),json.writeValueAsString(input))
            .stream().findFirst().orElseThrow(TrialService::conflict);
        if(audit.log(new AuditCommand("BUSINESS","report.manual.fill","report",docType(),result.id(),who,null,
            "月度补录",Map.of("kind",input.kind(),"version",result.version())))==null)throw denied();
        return result;
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void lock(LocalDate month,UUID owner,String specialty,String domain,Map<UUID,Integer> revisions){
        var who=actor("monthly:edit");
        check(who,owner,specialty,domain,true);
        mutex(month,owner,specialty,domain);
        var latest=manual(month,owner,specialty,domain);
        if(latest.isEmpty()||latest.size()!=revisions.size()
            ||latest.stream().anyMatch(v->!Objects.equals(v.version(),revisions.get(v.id()))))throw conflict();
        for(var v:latest)if(!v.locked()){
            db.update("update report.manual_fill set locked=true where id=?",v.id());
            if(audit.log(new AuditCommand("BUSINESS","report.manual.lock","report",docType(),v.id(),who,null,
                "月报引用原件锁定",Map.of("version",v.version())))==null)throw denied();
        }
    }
}
