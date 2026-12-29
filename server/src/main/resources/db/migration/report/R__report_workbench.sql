-- 报表事实按来源拆行。敏感原文、姓名、签名不进入读模型。
create or replace view report.v_equipment_attr as
select e.id,e.criticality,e.class_id,i.field_path,i.unit_code,
    e.attrs #>> string_to_array(i.field_path,'.') as field_value
from asset.equipment e left join sys.attr_field_index i on i.template_version_id=e.attr_version_id
    and i.searchable and i.scope='FIELD' and i.data_type in ('NUMBER','INTEGER')
    and i.field_path !~* '(phone|mobile|identity|credential|password|card|tel|secret|person|account)'
    and i.label !~ '(身份|电话|手机|账号|证号|密码|联系)'
    and jsonb_typeof(e.attrs #> string_to_array(i.field_path,'.'))='number';

create or replace view report.v_exec_unit_perf as
select w.id,w.exec_org_id,w.owner_org_id,w.specialty_code,w.domain_code,l.unit_id,w.equipment_id,w.location_id,
    w.doc_no,w.closed_at,w.response_on_time,w.finish_on_time,w.failure_counted,w.rework,w.updated_at,w.version,
    x.id completion_id,(x.proof->>'actualCost')::numeric actual,
    (select avg(score::numeric) from jsonb_array_elements_text(nullif(x.ratings,'null'::jsonb)) score) rating,
    (select sum((a.details->>'quantity')::numeric) from maint.wo_action a where a.wo_id=w.id
        and a.action='cost' and a.details#>>'{rate,kind}'='LABOR') hours
from maint.work_order w join asset.location l on l.id=w.location_id
-- 与工单对项目提供的结案依据保持相同关联，只有末级验收所属完工轮可参与金额与评分。
left join lateral (
    select c.id,c.proof,a.proof->'ratings' ratings from maint.wo_action last_action
    join maint.wo_acceptance_result r on r.wo_id=last_action.wo_id and r.wo_version=last_action.version
    join maint.wo_execution a on a.id=r.execution_id and a.action='accept' and a.wo_id=w.id and a.proof is not null
    join maint.wo_execution c on c.id=r.completion_id and c.action='complete' and c.wo_id=w.id and c.proof is not null
    where last_action.wo_id=w.id and last_action.version=w.version and last_action.action='accept'
      and last_action.to_state=w.status and c.actor=w.executor_id and a.completion_id=c.id and a.actor=last_action.actor
      and r.signature_id is not null
) x on true
where w.status='CLOSED' and w.closed_at is not null;

create or replace view report.v_spare_usage as
select a.id,a.wo_id,a.item_id,a.unit,a.item_name,a.part,a.qty,a.created_at,a.id line_id from maint.wo_side_line a
union all
select r.id,r.wo_id,a.item_id,a.unit,a.item_name,a.part,-r.qty,r.created_at,a.id
from maint.wo_side_return r join maint.wo_side_line a on a.id=r.line_id and r.wo_id=a.wo_id;

create or replace view report.v_hazard as
select h.id,h.owner_org_id,h.doc_no,h.status,h.level_code,h.equipment_id,h.location_id,h.anomaly_id,
    h.created_at,h.found_at,h.due_at,h.version,h.major,coalesce(h.updated_at,h.created_at) as updated_at,
    e.specialty_code,e.domain_code,e.unit_id
from hazard.hazard h left join asset.equipment e on e.id=h.equipment_id;

create or replace view report.v_risk as
select m.id,o.owner_org_id,o.code,e.grade,m.detail,m.plan_id,m.version,coalesce(m.updated_at,m.created_at) updated_at
from hazard.risk_measure m join hazard.risk_event e on e.id=m.event_id
join hazard.risk_unit u on u.id=e.unit_id join hazard.risk_object o on o.id=u.object_id;

create or replace view report.v_entry as
select e.id,e.event_at,e.received_at,e.direction,e.person_id,e.location_id,p.id entry_id,p.doc_no,p.owner_org_id,
    p.specialty_code,p.company_id,(s.receipt_id=e.id) current_receipt,s.inside
from contractor.access_event e join contractor.pass c on c.id=e.pass_id and c.person_id=e.person_id
join contractor.entry_permit p on p.id=c.entry_id left join contractor.presence s on s.person_id=e.person_id;

create or replace view report.v_material as
select m.id,m.pass_id,m.name,m.unit,p.owner_org_id,p.specialty_code,p.status,p.nature,p.sub_kind,p.doc_no,
    p.created_at,m.updated_at,m.qty_in,m.qty_out,m.qty_returned,
    case when p.sub_kind='OUTSOURCE_REPAIR' then m.qty_out-m.qty_returned
        when p.nature='EXTERNAL' then m.qty_in-m.qty_out else m.qty_planned-m.qty_out end remaining
from contractor.material_line m join contractor.material_pass p on p.id=m.pass_id;

create or replace view report.v_management as
select 'CLOSED'::text kind,w.id source_id,w.equipment_id::uuid equipment_id,w.owner_org_id owner_org_id,w.unit_id::uuid unit_id,
    w.specialty_code::text specialty_code,w.domain_code::text domain_code,(w.exec_org_id)::text state,(w.version)::text detail,(1)::numeric amount,
    (w.closed_at)::timestamptz occurred,(w.updated_at)::timestamptz received,w.doc_no::text reference,w.completion_id::uuid parent_id,
    'WO'::text doc_type,w.id doc_id,'maint:wo:view'::text permission,w.location_id::uuid location_id
from report.v_exec_unit_perf w
union all
select 'SCORE'::text kind,w.id source_id,w.equipment_id::uuid equipment_id,w.owner_org_id owner_org_id,w.unit_id::uuid unit_id,
    w.specialty_code::text specialty_code,w.domain_code::text domain_code,(w.exec_org_id)::text state,(w.version)::text detail,(w.rating)::numeric amount,
    (w.closed_at)::timestamptz occurred,(w.updated_at)::timestamptz received,w.doc_no::text reference,w.completion_id::uuid parent_id,
    'WO'::text doc_type,w.id doc_id,'maint:wo:view'::text permission,w.location_id::uuid location_id
from report.v_exec_unit_perf w
union all
select 'LABOR'::text kind,w.id source_id,w.equipment_id::uuid equipment_id,w.owner_org_id owner_org_id,w.unit_id::uuid unit_id,
    w.specialty_code::text specialty_code,w.domain_code::text domain_code,(w.exec_org_id)::text state,(w.version)::text detail,(w.hours)::numeric amount,
    (w.closed_at)::timestamptz occurred,(w.updated_at)::timestamptz received,w.doc_no::text reference,w.completion_id::uuid parent_id,
    'WO'::text doc_type,w.id doc_id,'maint:wo:cost'::text permission,w.location_id::uuid location_id
from report.v_exec_unit_perf w
union all
select 'TIMELY_RESPONSE'::text kind,w.id source_id,w.equipment_id::uuid equipment_id,w.owner_org_id owner_org_id,w.unit_id::uuid unit_id,
    w.specialty_code::text specialty_code,w.domain_code::text domain_code,(w.exec_org_id)::text state,(w.version)::text detail,(w.response_on_time::int)::numeric amount,
    (w.closed_at)::timestamptz occurred,(w.updated_at)::timestamptz received,w.doc_no::text reference,w.completion_id::uuid parent_id,
    'WO'::text doc_type,w.id doc_id,'maint:wo:view'::text permission,w.location_id::uuid location_id
from report.v_exec_unit_perf w
union all
select 'TIMELY_FINISH'::text kind,w.id source_id,w.equipment_id::uuid equipment_id,w.owner_org_id owner_org_id,w.unit_id::uuid unit_id,
    w.specialty_code::text specialty_code,w.domain_code::text domain_code,(w.exec_org_id)::text state,(w.version)::text detail,(w.finish_on_time::int)::numeric amount,
    (w.closed_at)::timestamptz occurred,(w.updated_at)::timestamptz received,w.doc_no::text reference,w.completion_id::uuid parent_id,
    'WO'::text doc_type,w.id doc_id,'maint:wo:view'::text permission,w.location_id::uuid location_id
from report.v_exec_unit_perf w
union all
select 'CLOSED_REWORK'::text kind,w.id source_id,w.equipment_id::uuid equipment_id,w.owner_org_id owner_org_id,w.unit_id::uuid unit_id,
    w.specialty_code::text specialty_code,w.domain_code::text domain_code,(w.exec_org_id)::text state,(w.version)::text detail,(case when w.failure_counted then w.rework::int end)::numeric amount,
    (w.closed_at)::timestamptz occurred,(w.updated_at)::timestamptz received,w.doc_no::text reference,w.completion_id::uuid parent_id,
    'WO'::text doc_type,w.id doc_id,'maint:wo:view'::text permission,w.location_id::uuid location_id
from report.v_exec_unit_perf w
union all
select 'USAGE'::text kind,c.id source_id,w.equipment_id::uuid equipment_id,w.owner_org_id owner_org_id,l.unit_id::uuid unit_id,
    w.specialty_code::text specialty_code,w.domain_code::text domain_code,(c.item_id)::text state,(c.item_name||' · '||c.unit)::text detail,(c.qty)::numeric amount,
    (c.created_at)::timestamptz occurred,(c.created_at)::timestamptz received,w.doc_no::text reference,w.id::uuid parent_id,
    'WO'::text doc_type,w.id doc_id,'maint:wo:cost'::text permission,w.location_id::uuid location_id
from report.v_spare_usage c join maint.work_order w on w.id=c.wo_id join asset.location l on l.id=w.location_id
union all
select 'COST_LINE'::text kind,c.id source_id,w.equipment_id::uuid equipment_id,w.owner_org_id owner_org_id,l.unit_id::uuid unit_id,
    w.specialty_code::text specialty_code,w.domain_code::text domain_code,(case when c.details#>>'{rate,unitKind}'='OUTSOURCE' then 'OUTSOURCE' else c.details#>>'{rate,kind}' end)::text state,(c.details#>>'{rate,unit}')::text detail,(c.details->>'amount')::numeric amount,
    (c.acted_at)::timestamptz occurred,(c.acted_at)::timestamptz received,w.doc_no::text reference,w.id::uuid parent_id,
    'WO'::text doc_type,w.id doc_id,'maint:wo:cost'::text permission,w.location_id::uuid location_id
from maint.wo_action c join maint.work_order w on w.id=c.wo_id join asset.location l on l.id=w.location_id where c.action='cost'
union all
select 'HAZARD'::text kind,w.id source_id,w.equipment_id::uuid equipment_id,w.owner_org_id owner_org_id,w.unit_id::uuid unit_id,
    w.specialty_code::text specialty_code,w.domain_code::text domain_code,(w.status)::text state,(w.level_code)::text detail,(1)::numeric amount,
    (w.found_at)::timestamptz occurred,(w.updated_at)::timestamptz received,w.doc_no::text reference,w.anomaly_id::uuid parent_id,
    'HAZARD'::text doc_type,w.id doc_id,'hazard:hazard:view'::text permission,w.location_id::uuid location_id
from report.v_hazard w
union all
select 'HAZARD_DUE'::text kind,w.id source_id,w.equipment_id::uuid equipment_id,w.owner_org_id owner_org_id,w.unit_id::uuid unit_id,
    w.specialty_code::text specialty_code,w.domain_code::text domain_code,(w.status)::text state,(w.level_code)::text detail,(1)::numeric amount,
    (w.due_at)::timestamptz occurred,(w.updated_at)::timestamptz received,w.doc_no::text reference,w.anomaly_id::uuid parent_id,
    'HAZARD'::text doc_type,w.id doc_id,'hazard:hazard:view'::text permission,w.location_id::uuid location_id
from report.v_hazard w where w.due_at is not null
union all
select 'INTERLOCK'::text kind,w.id source_id,w.equipment_id::uuid equipment_id,w.owner_org_id owner_org_id,w.unit_id::uuid unit_id,
    w.specialty_code::text specialty_code,w.domain_code::text domain_code,(w.status)::text state,(w.payload->>'result')::text detail,(case when w.payload#>>'{plan,required}'='true' then 1 end)::numeric amount,
    (w.created_at)::timestamptz occurred,(w.updated_at)::timestamptz received,w.code::text reference,null::uuid parent_id,
    'PROFESSIONAL'::text doc_type,w.id doc_id,'specialty:compliance:view'::text permission,w.location_id::uuid location_id
from specialty.professional w where w.kind='INTERLOCK' and coalesce(w.payload->>'source',w.payload->>'moc',w.payload->>'backlog',w.payload->>'order') is null
union all
select 'TML'::text kind,w.id source_id,w.equipment_id::uuid equipment_id,w.owner_org_id owner_org_id,w.unit_id::uuid unit_id,
    w.specialty_code::text specialty_code,w.domain_code::text domain_code,(w.status)::text state,(w.payload->>'result')::text detail,(case when w.payload->>'alert' is not null then 1 else 0 end)::numeric amount,
    (coalesce((w.payload->>'observed')::timestamptz,w.created_at))::timestamptz occurred,(w.updated_at)::timestamptz received,w.code::text reference,null::uuid parent_id,
    'PROFESSIONAL'::text doc_type,w.id doc_id,'specialty:compliance:view'::text permission,w.location_id::uuid location_id
from specialty.professional w where w.kind='TML' and w.payload->>'observed' is not null and coalesce(w.payload->>'source',w.payload->>'moc',w.payload->>'backlog',w.payload->>'order') is null
union all
select 'LDAR'::text kind,w.id source_id,w.equipment_id::uuid equipment_id,w.owner_org_id owner_org_id,w.unit_id::uuid unit_id,
    w.specialty_code::text specialty_code,w.domain_code::text domain_code,(w.status)::text state,(w.payload->>'result')::text detail,(case w.payload->>'result' when 'FAIL' then 1 when 'PASS' then 0 end)::numeric amount,
    (coalesce((w.payload->>'observed')::timestamptz,w.created_at))::timestamptz occurred,(w.updated_at)::timestamptz received,w.code::text reference,null::uuid parent_id,
    'PROFESSIONAL'::text doc_type,w.id doc_id,'specialty:compliance:view'::text permission,w.location_id::uuid location_id
from specialty.professional w where w.kind='LDAR' and w.payload->>'observed' is not null and coalesce(w.payload->>'source',w.payload->>'moc',w.payload->>'backlog',w.payload->>'order') is null
union all
select 'LDAR_REPAIR'::text,e.id,w.equipment_id,w.owner_org_id,w.unit_id,w.specialty_code::text,w.domain_code::text,
    last_seen.snapshot->>'status',e.snapshot->>'finalDue',
    case when last_seen.snapshot->>'backlog' is not null or last_seen.snapshot->>'repaired' is null
           or last_seen.snapshot->>'firstRepair' is null then null
         else (((last_seen.snapshot->>'firstRepair')::date <= (e.snapshot->>'firstDue')::date)
           and ((last_seen.snapshot->>'repaired')::date <= (e.snapshot->>'finalDue')::date))::int::numeric end,
    (e.snapshot->>'observed')::timestamptz,last_seen.created_at,w.code::text,w.id,
    'PROFESSIONAL'::text,w.id,'specialty:compliance:view'::text,w.location_id
from specialty.professional w join specialty.professional_entry e on e.doc_id=w.id and e.snapshot->>'leak'=e.id::text
join lateral (select a.snapshot,a.created_at from specialty.professional_entry a
    where a.doc_id=w.id and a.snapshot->>'leak'=e.id::text order by a.version desc limit 1) last_seen on true
where w.kind='LDAR' and w.payload->>'observed' is not null and coalesce(w.payload->>'source',w.payload->>'moc',w.payload->>'backlog',w.payload->>'order',
    last_seen.snapshot->>'order',last_seen.snapshot->>'backlog') is null
union all
select 'ELEC'::text,cycle.id,w.equipment_id,w.owner_org_id,w.unit_id,w.specialty_code::text,w.domain_code::text,
    proof.snapshot->>'result',cycle.due::text,
    (((proof.snapshot->>'observed')::timestamptz at time zone 'Asia/Shanghai')::date<=cycle.due)::int::numeric,
    cycle.due::timestamp at time zone 'Asia/Shanghai',coalesce(proof.created_at,cycle.created_at),w.code::text,w.id,
    'PROFESSIONAL'::text,w.id,'specialty:compliance:view'::text,w.location_id
from specialty.professional w
join lateral (
    select distinct on(snapshot->>'due') id,version,created_at,(snapshot->>'due')::date due
    from specialty.professional_entry where doc_id=w.id and snapshot->>'due' is not null
    order by snapshot->>'due',version
) cycle on true
left join lateral (
    select e.snapshot,e.created_at from specialty.professional_entry e
    join specialty.professional_entry prev on prev.doc_id=e.doc_id and prev.version=e.version-1
    where e.doc_id=w.id and e.version>cycle.version and e.action in ('record','recheck')
        and (prev.snapshot->>'due')::date=cycle.due and e.snapshot->>'result'='PASS'
        and coalesce(prev.snapshot->>'order',prev.snapshot->>'source',prev.snapshot->>'moc') is null
    order by e.version limit 1
) proof on true
where w.kind='ELEC' and coalesce(w.payload->>'source',w.payload->>'moc',w.payload->>'backlog',w.payload->>'order') is null
union all
select 'MATERIAL'::text kind,v.id source_id,null::uuid equipment_id,v.owner_org_id owner_org_id,null::uuid unit_id,
    v.specialty_code::text specialty_code,null::text domain_code,(v.nature)::text state,(v.name||' · '||v.unit)::text detail,(remaining)::numeric amount,
    (v.created_at)::timestamptz occurred,(v.updated_at)::timestamptz received,v.doc_no::text reference,v.pass_id::uuid parent_id,
    'MATERIAL_PASS'::text doc_type,v.pass_id doc_id,'contractor:material:view'::text permission,null::uuid location_id
from report.v_material v
union all
select 'OUTBOUND'::text kind,v.id source_id,null::uuid equipment_id,v.owner_org_id owner_org_id,null::uuid unit_id,
    v.specialty_code::text specialty_code,null::text domain_code,(v.nature)::text state,(v.name||' · '||v.unit)::text detail,(qty_out)::numeric amount,
    (v.created_at)::timestamptz occurred,(v.updated_at)::timestamptz received,v.doc_no::text reference,v.pass_id::uuid parent_id,
    'MATERIAL_PASS'::text doc_type,v.pass_id doc_id,'contractor:material:view'::text permission,null::uuid location_id
from report.v_material v
union all
select 'RETURNED'::text kind,v.id source_id,null::uuid equipment_id,v.owner_org_id owner_org_id,null::uuid unit_id,
    v.specialty_code::text specialty_code,null::text domain_code,(v.nature)::text state,(v.name||' · '||v.unit)::text detail,(qty_returned)::numeric amount,
    (v.created_at)::timestamptz occurred,(v.updated_at)::timestamptz received,v.doc_no::text reference,v.pass_id::uuid parent_id,
    'MATERIAL_PASS'::text doc_type,v.pass_id doc_id,'contractor:material:view'::text permission,null::uuid location_id
from report.v_material v
union all
select 'INBOUND'::text kind,v.id source_id,null::uuid equipment_id,v.owner_org_id owner_org_id,null::uuid unit_id,
    v.specialty_code::text specialty_code,null::text domain_code,(v.nature)::text state,(v.name||' · '||v.unit)::text detail,(qty_in)::numeric amount,
    (v.created_at)::timestamptz occurred,(v.updated_at)::timestamptz received,v.doc_no::text reference,v.pass_id::uuid parent_id,
    'MATERIAL_PASS'::text doc_type,v.pass_id doc_id,'contractor:material:view'::text permission,null::uuid location_id
from report.v_material v
union all
select 'EXTERNAL_REPAIR'::text,v.id,null::uuid,v.owner_org_id,null::uuid,
    v.specialty_code::text,null::text,v.status::text,(v.name||' · '||v.unit)::text,v.remaining::numeric,
    v.created_at,v.updated_at,v.doc_no::text,v.pass_id,'MATERIAL_PASS'::text,v.pass_id,'contractor:material:view'::text,null::uuid
from report.v_material v where v.sub_kind='OUTSOURCE_REPAIR' and v.status='OUT' and v.remaining>0
union all
select 'PROJECT'::text kind,v.id source_id,v.equipment_id::uuid equipment_id,v.owner_org_id owner_org_id,null::uuid unit_id,
    v.specialty_code::text specialty_code,v.domain_code::text domain_code,(v.status)::text state,(case when exists(select 1 from project.turnaround t where t.project_id=v.id)
        then 'TURNAROUND/' else 'PROJECT/' end||v.version)::text detail,(1)::numeric amount,
    (v.created_at)::timestamptz occurred,(v.updated_at)::timestamptz received,v.doc_no::text reference,null::uuid parent_id,
    'PROJECT'::text doc_type,v.id doc_id,'project:project:view'::text permission,v.location_id::uuid location_id
from project.project v;

create or replace view report.v_project_link as
select id,source_type,source_id from project.project where source_id is not null;
revoke all on report.v_project_link from public;
grant select on report.v_project_link to eam_app;
create or replace view report.v_risk_check_record as
select t.id,r.owner_org_id,r.code,r.grade,t.status,t.window_end,t.created_at,r.id measure_id
from report.v_risk r join inspection.task t on t.plan_id=r.plan_id and t.owner_org_id=r.owner_org_id;
revoke all on report.v_risk_check_record from public;
grant select on report.v_risk_check_record to eam_app;

create or replace view report.v_all_facts as
select v.* from report.v_trial_source v
where (v.kind<>'COST' or exists(select 1 from report.v_exec_unit_perf e where e.id=v.parent_id and e.completion_id=v.source_id))
and (v.kind<>'DOWNTIME' or exists(
    select 1 from maint.wo_completion_record c where c.id=v.source_id and not exists(
        select 1 from maint.wo_completion_record next_record
        where next_record.wo_id=c.wo_id and next_record.round_id=c.round_id and next_record.wo_version>c.wo_version)))
union all select * from report.v_management;
revoke all on report.v_equipment_attr from public;
grant select on report.v_equipment_attr to eam_app;
revoke all on report.v_exec_unit_perf from public;
grant select on report.v_exec_unit_perf to eam_app;
revoke all on report.v_spare_usage from public;
grant select on report.v_spare_usage to eam_app;
revoke all on report.v_hazard from public;
grant select on report.v_hazard to eam_app;
revoke all on report.v_risk from public;
grant select on report.v_risk to eam_app;
revoke all on report.v_entry from public;
grant select on report.v_entry to eam_app;
revoke all on report.v_material from public;
grant select on report.v_material to eam_app;
revoke all on report.v_management from public;
grant select on report.v_management to eam_app;
revoke all on report.v_all_facts from public;
grant select on report.v_all_facts to eam_app;
