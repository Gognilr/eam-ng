-- B13 各行独立来源。时间和当前权限在应用查询时约束。
create or replace view report.v_equipment as
select 'EQUIPMENT'::text kind,e.id source_id,e.id equipment_id,e.owner_org_id owner_org_id,e.unit_id unit_id,
       e.specialty_code::text specialty_code,e.domain_code::text domain_code,(e.use_status)::text state,(e.tech_status)::text detail,
       (1)::numeric amount,(e.created_at)::timestamptz occurred,(coalesce(e.updated_at,e.created_at))::timestamptz received,
       (e.equip_code)::text reference,null::uuid parent_id,'EQUIPMENT'::text doc_type,e.id doc_id,'asset:equipment:view'::text permission,null::uuid location_id
from asset.equipment e
union all
select 'SEAL'::text kind,e.id source_id,e.id equipment_id,e.owner_org_id owner_org_id,e.unit_id unit_id,
       e.specialty_code::text specialty_code,e.domain_code::text domain_code,('STATIC')::text state,(null)::text detail,
       (e.static_seal_count)::numeric amount,(e.created_at)::timestamptz occurred,(coalesce(e.updated_at,e.created_at))::timestamptz received,
       (e.equip_code)::text reference,null::uuid parent_id,'EQUIPMENT'::text doc_type,e.id doc_id,'asset:equipment:view'::text permission,null::uuid location_id
from asset.equipment e
union all
select 'SEAL'::text kind,e.id source_id,e.id equipment_id,e.owner_org_id owner_org_id,e.unit_id unit_id,
       e.specialty_code::text specialty_code,e.domain_code::text domain_code,('DYNAMIC')::text state,(null)::text detail,
       (e.dynamic_seal_count)::numeric amount,(e.created_at)::timestamptz occurred,(coalesce(e.updated_at,e.created_at))::timestamptz received,
       (e.equip_code)::text reference,null::uuid parent_id,'EQUIPMENT'::text doc_type,e.id doc_id,'asset:equipment:view'::text permission,null::uuid location_id
from asset.equipment e;

create or replace view report.v_install as
select 'INSTALL'::text kind,h.id source_id,e.id equipment_id,e.owner_org_id owner_org_id,e.unit_id unit_id,
       e.specialty_code::text specialty_code,e.domain_code::text domain_code,('INSTALL')::text state,(h.removed_at)::text detail,
       (null)::numeric amount,(h.installed_at)::timestamptz occurred,(h.created_at)::timestamptz received,
       (e.equip_code)::text reference,null::uuid parent_id,'EQUIPMENT'::text doc_type,e.id doc_id,'asset:equipment:view'::text permission,h.location_id location_id
from asset.install_hist h join asset.equipment e on e.id=h.equipment_id;

create or replace view report.v_runtime_monthly as
select 'RUN'::text kind,v.id source_id,e.id equipment_id,e.owner_org_id owner_org_id,e.unit_id unit_id,
       e.specialty_code::text specialty_code,e.domain_code::text domain_code,(v.event_type)::text state,(case when v.voided then 'VOID' end)::text detail,
       (null)::numeric amount,(v.occurred_at)::timestamptz occurred,(v.created_at)::timestamptz received,
       (e.equip_code)::text reference,null::uuid parent_id,'EQUIPMENT'::text doc_type,e.id doc_id,'asset:equipment:view'::text permission,null::uuid location_id
from asset.run_event v join asset.equipment e on e.id=v.equipment_id
union all
select 'RUNTIME'::text kind,e.id source_id,e.id equipment_id,e.owner_org_id owner_org_id,e.unit_id unit_id,
       e.specialty_code::text specialty_code,e.domain_code::text domain_code,(case when d.needs_review then 'REVIEW' else 'VALID' end)::text state,(d.day)::text detail,
       (d.run_micros/3600000000::numeric)::numeric amount,(d.day::timestamp at time zone 'Asia/Shanghai')::timestamptz occurred,(d.computed_at)::timestamptz received,
       (e.equip_code)::text reference,null::uuid parent_id,'EQUIPMENT'::text doc_type,e.id doc_id,'asset:equipment:view'::text permission,null::uuid location_id
from asset.runtime_daily d join asset.equipment e on e.id=d.equipment_id;

create or replace view report.v_work_order as
select 'WO'::text kind,w.id source_id,w.equipment_id equipment_id,w.owner_org_id owner_org_id,l.unit_id unit_id,
       w.specialty_code::text specialty_code,w.domain_code::text domain_code,(w.status)::text state,(w.wo_type_code)::text detail,
       (1)::numeric amount,(w.occurred_at)::timestamptz occurred,(w.created_at)::timestamptz received,
       (w.doc_no)::text reference,w.installation_id parent_id,'WO'::text doc_type,w.id doc_id,'maint:wo:view'::text permission,w.location_id location_id
from maint.work_order w join asset.install_hist h on h.id=w.installation_id and h.equipment_id=w.equipment_id join asset.location l on l.id=h.location_id
union all
select 'FAILURE'::text kind,w.id source_id,w.equipment_id equipment_id,w.owner_org_id owner_org_id,l.unit_id unit_id,
       w.specialty_code::text specialty_code,w.domain_code::text domain_code,(w.status)::text state,(w.wo_type_code)::text detail,
       (w.failure_counted::int)::numeric amount,(w.occurred_at)::timestamptz occurred,(w.created_at)::timestamptz received,
       (w.doc_no)::text reference,w.installation_id parent_id,'WO'::text doc_type,w.id doc_id,'maint:wo:view'::text permission,w.location_id location_id
from maint.work_order w join asset.install_hist h on h.id=w.installation_id and h.equipment_id=w.equipment_id join asset.location l on l.id=h.location_id
union all
select 'REWORK'::text kind,w.id source_id,w.equipment_id equipment_id,w.owner_org_id owner_org_id,l.unit_id unit_id,
       w.specialty_code::text specialty_code,w.domain_code::text domain_code,(w.status)::text state,(w.wo_type_code)::text detail,
       (w.rework::int)::numeric amount,(w.occurred_at)::timestamptz occurred,(w.created_at)::timestamptz received,
       (w.doc_no)::text reference,w.installation_id parent_id,'WO'::text doc_type,w.id doc_id,'maint:wo:view'::text permission,w.location_id location_id
from maint.work_order w join asset.install_hist h on h.id=w.installation_id and h.equipment_id=w.equipment_id join asset.location l on l.id=h.location_id
union all
select 'RESPONSE'::text kind,w.id source_id,w.equipment_id equipment_id,w.owner_org_id owner_org_id,l.unit_id unit_id,
       w.specialty_code::text specialty_code,w.domain_code::text domain_code,(w.status)::text state,(w.response_due_at)::text detail,
       (w.response_on_time::int)::numeric amount,(w.occurred_at)::timestamptz occurred,(w.created_at)::timestamptz received,
       (w.doc_no)::text reference,w.installation_id parent_id,'WO'::text doc_type,w.id doc_id,'maint:wo:view'::text permission,w.location_id location_id
from maint.work_order w join asset.install_hist h on h.id=w.installation_id and h.equipment_id=w.equipment_id join asset.location l on l.id=h.location_id
union all
select 'FINISH'::text kind,w.id source_id,w.equipment_id equipment_id,w.owner_org_id owner_org_id,l.unit_id unit_id,
       w.specialty_code::text specialty_code,w.domain_code::text domain_code,(w.status)::text state,(w.finish_due_at)::text detail,
       (w.finish_on_time::int)::numeric amount,(w.occurred_at)::timestamptz occurred,(w.created_at)::timestamptz received,
       (w.doc_no)::text reference,w.installation_id parent_id,'WO'::text doc_type,w.id doc_id,'maint:wo:view'::text permission,w.location_id location_id
from maint.work_order w join asset.install_hist h on h.id=w.installation_id and h.equipment_id=w.equipment_id join asset.location l on l.id=h.location_id;

create or replace view report.v_execution as
select 'PART'::text kind,v.id source_id,w.equipment_id equipment_id,w.owner_org_id owner_org_id,l.unit_id unit_id,
       w.specialty_code::text specialty_code,w.domain_code::text domain_code,(v.unit)::text state,(v.item_name)::text detail,
       (v.qty)::numeric amount,(v.created_at)::timestamptz occurred,(v.created_at)::timestamptz received,
       (w.doc_no)::text reference,w.id parent_id,'WO'::text doc_type,w.id doc_id,'maint:wo:view'::text permission,w.location_id location_id
from maint.work_order w join asset.install_hist h on h.id=w.installation_id and h.equipment_id=w.equipment_id join asset.location l on l.id=h.location_id join maint.wo_side_line v on v.wo_id=w.id
union all
select 'RETURN'::text kind,v.id source_id,w.equipment_id equipment_id,w.owner_org_id owner_org_id,l.unit_id unit_id,
       w.specialty_code::text specialty_code,w.domain_code::text domain_code,('RETURN')::text state,(v.line_id)::text detail,
       (-v.qty)::numeric amount,(v.created_at)::timestamptz occurred,(v.created_at)::timestamptz received,
       (w.doc_no)::text reference,w.id parent_id,'WO'::text doc_type,w.id doc_id,'maint:wo:view'::text permission,w.location_id location_id
from maint.work_order w join asset.install_hist h on h.id=w.installation_id and h.equipment_id=w.equipment_id join asset.location l on l.id=h.location_id join maint.wo_side_return v on v.wo_id=w.id
union all
select 'ROUND'::text kind,v.id source_id,w.equipment_id equipment_id,w.owner_org_id owner_org_id,l.unit_id unit_id,
       w.specialty_code::text specialty_code,w.domain_code::text domain_code,(w.status)::text state,(v.round_no)::text detail,
       (1)::numeric amount,(v.created_at)::timestamptz occurred,(v.created_at)::timestamptz received,
       (w.doc_no)::text reference,w.id parent_id,'WO'::text doc_type,w.id doc_id,'maint:wo:view'::text permission,w.location_id location_id
from maint.work_order w join asset.install_hist h on h.id=w.installation_id and h.equipment_id=w.equipment_id join asset.location l on l.id=h.location_id join maint.wo_acceptance_round v on v.wo_id=w.id
union all
select 'DOWNTIME'::text kind,v.id source_id,w.equipment_id equipment_id,w.owner_org_id owner_org_id,l.unit_id unit_id,
       w.specialty_code::text specialty_code,w.domain_code::text domain_code,(w.status)::text state,(v.shutdown_end)::text detail,
       (extract(epoch from (v.shutdown_end-v.shutdown_start))/60)::numeric amount,(v.shutdown_start)::timestamptz occurred,(v.created_at)::timestamptz received,
       (w.doc_no)::text reference,w.id parent_id,'WO'::text doc_type,w.id doc_id,'maint:wo:view'::text permission,w.location_id location_id
from maint.work_order w join asset.install_hist h on h.id=w.installation_id and h.equipment_id=w.equipment_id join asset.location l on l.id=h.location_id join maint.wo_completion_record v on v.wo_id=w.id and w.failure_counted
union all
select 'WAIT'::text kind,v.id source_id,w.equipment_id equipment_id,w.owner_org_id owner_org_id,l.unit_id unit_id,
       w.specialty_code::text specialty_code,w.domain_code::text domain_code,(v.reason_code)::text state,(v.stops_clock)::text detail,
       (v.minutes)::numeric amount,(v.started_at)::timestamptz occurred,(v.created_at)::timestamptz received,
       (w.doc_no)::text reference,w.id parent_id,'WO'::text doc_type,w.id doc_id,'maint:wo:view'::text permission,w.location_id location_id
from maint.work_order w join asset.install_hist h on h.id=w.installation_id and h.equipment_id=w.equipment_id join asset.location l on l.id=h.location_id join maint.wo_suspension v on v.wo_id=w.id;

create or replace view report.v_insp_leak_monthly as
select 'OBSERVATION'::text kind,v.id source_id,v.equipment_id equipment_id,v.owner_org_id owner_org_id,v.unit_id unit_id,
       e.specialty_code::text specialty_code,e.domain_code::text domain_code,(case when v.time_suspect then 'REVIEW' else x.timing end)::text state,(v.point_code)::text detail,
       (v.value_int)::numeric amount,(v.record_at)::timestamptz occurred,(v.received_at)::timestamptz received,
       (e.equip_code)::text reference,v.task_id parent_id,'INSP_TASK'::text doc_type,v.task_id doc_id,'inspection:record:view'::text permission,null::uuid location_id
from inspection.record v join asset.equipment e on e.id=v.equipment_id join inspection.execution x on x.op_id=v.op_id
union all
select 'LEAK'::text kind,v.id source_id,v.equipment_id equipment_id,v.owner_org_id owner_org_id,v.unit_id unit_id,
       e.specialty_code::text specialty_code,e.domain_code::text domain_code,(case when v.time_suspect then 'REVIEW' else v.leak_kind end)::text state,(v.point_code)::text detail,
       (v.value_int)::numeric amount,(v.record_at)::timestamptz occurred,(v.received_at)::timestamptz received,
       (e.equip_code)::text reference,v.task_id parent_id,'INSP_TASK'::text doc_type,v.task_id doc_id,'inspection:record:view'::text permission,null::uuid location_id
from inspection.record v join asset.equipment e on e.id=v.equipment_id join inspection.execution x on x.op_id=v.op_id where v.leak_kind in ('STATIC','DYNAMIC');

create or replace view report.v_insp_task as
select 'INSP_TASK'::text kind,t.id source_id,null::uuid equipment_id,t.owner_org_id owner_org_id,t.unit_id unit_id,
       null::text specialty_code,null::text domain_code,(t.status)::text state,(t.withdrawn_at)::text detail,
       (1)::numeric amount,(t.window_end)::timestamptz occurred,(t.created_at)::timestamptz received,
       (t.plan_name)::text reference,null::uuid parent_id,'INSP_TASK'::text doc_type,t.id doc_id,'inspection:task:view'::text permission,null::uuid location_id
from inspection.task t
union all
select 'ASSESSMENT'::text kind,v.id source_id,null::uuid equipment_id,t.owner_org_id owner_org_id,t.unit_id unit_id,
       null::text specialty_code,null::text domain_code,(v.kind)::text state,(v.timing)::text detail,
       (v.time_suspect::int)::numeric amount,(t.window_end)::timestamptz occurred,(v.assessed_at)::timestamptz received,
       (t.plan_name)::text reference,v.task_id parent_id,'INSP_TASK'::text doc_type,t.id doc_id,'inspection:task:view'::text permission,null::uuid location_id
from inspection.assessment v join inspection.task t on t.id=v.task_id;

create or replace view report.v_anomaly as
select 'ANOMALY'::text kind,v.id source_id,v.equipment_id equipment_id,v.owner_org_id owner_org_id,v.unit_id unit_id,
       v.specialty_code::text specialty_code,v.domain_code::text domain_code,(v.status)::text state,(v.level)::text detail,
       (v.occurrence_count)::numeric amount,(v.first_found_at)::timestamptz occurred,(v.latest_received_at)::timestamptz received,
       (v.doc_no)::text reference,null::uuid parent_id,'INSP_ANOMALY'::text doc_type,v.id doc_id,'inspection:anomaly:view'::text permission,null::uuid location_id
from inspection.anomaly v;

create or replace view report.v_pm_due as
select 'PM_DUE'::text kind,p.id source_id,p.equipment_id equipment_id,p.owner_org_id owner_org_id,p.unit_id unit_id,
       p.specialty_code::text specialty_code,p.domain_code::text domain_code,(p.status)::text state,(p.body->>'type')::text detail,
       (case when w.closed_at is not null then ((w.closed_at at time zone 'Asia/Shanghai')::date<=coalesce(p.finish_date,p.planned_date,p.original_date))::int end)::numeric amount,(coalesce(p.finish_date,p.planned_date,p.original_date,(p.created_at at time zone 'Asia/Shanghai')::date)::timestamp at time zone 'Asia/Shanghai')::timestamptz occurred,(p.created_at)::timestamptz received,
       (p.kind)::text reference,p.wo_id parent_id,'PM_DUE'::text doc_type,p.id doc_id,'pm:due:view'::text permission,null::uuid location_id
from pm.due p left join maint.work_order w on w.id=p.wo_id;

create or replace view report.v_pm_plan_item as
select 'PM_ITEM'::text kind,p.id source_id,p.equipment_id equipment_id,p.owner_org_id owner_org_id,p.unit_id unit_id,
       p.specialty_code::text specialty_code,p.domain_code::text domain_code,(p.status)::text state,(p.body->>'type')::text detail,
       (case when w.closed_at is not null then ((w.closed_at at time zone 'Asia/Shanghai')::date<=coalesce(p.finish_date,p.planned_date,p.original_date))::int end)::numeric amount,(coalesce(p.finish_date,p.planned_date,p.original_date,(p.created_at at time zone 'Asia/Shanghai')::date)::timestamp at time zone 'Asia/Shanghai')::timestamptz occurred,(p.created_at)::timestamptz received,
       (p.kind)::text reference,p.wo_id parent_id,'PM_ITEM'::text doc_type,p.id doc_id,'pm:plan:view'::text permission,null::uuid location_id
from pm.plan_item p left join maint.work_order w on w.id=p.wo_id;

create or replace view report.v_pm_lube_record as
select 'PM_RECORD'::text kind,p.id source_id,p.equipment_id equipment_id,p.owner_org_id owner_org_id,p.unit_id unit_id,
       p.specialty_code::text specialty_code,p.domain_code::text domain_code,(p.status)::text state,(p.body->>'type')::text detail,
       (case when w.closed_at is not null then ((w.closed_at at time zone 'Asia/Shanghai')::date<=coalesce(p.finish_date,p.planned_date,p.original_date))::int end)::numeric amount,(coalesce(p.finish_date,p.planned_date,p.original_date,(p.created_at at time zone 'Asia/Shanghai')::date)::timestamp at time zone 'Asia/Shanghai')::timestamptz occurred,(p.created_at)::timestamptz received,
       (p.kind)::text reference,p.wo_id parent_id,'PM_RECORD'::text doc_type,p.id doc_id,'pm:lube:view'::text permission,null::uuid location_id
from pm.lube_record p left join maint.work_order w on w.id=p.wo_id;

create or replace view report.v_compliance_task as
select 'COMPLIANCE'::text kind,t.id source_id,i.equipment_id equipment_id,t.owner_org_id owner_org_id,i.unit_id unit_id,
       t.specialty_code::text specialty_code,t.domain_code::text domain_code,(t.status)::text state,(i.item_type)::text detail,
       (t.on_time::int)::numeric amount,(t.due_date::timestamp at time zone 'Asia/Shanghai')::timestamptz occurred,(t.created_at)::timestamptz received,
       (i.equipment_code)::text reference,t.item_id parent_id,'COMPLIANCE'::text doc_type,t.id doc_id,'specialty:compliance:view'::text permission,null::uuid location_id
from specialty.compliance_task t join specialty.compliance_item i on i.id=t.item_id;

create or replace view report.v_wo_action as
select 'WO_ACTION'::text kind,v.id source_id,w.equipment_id,w.owner_org_id,l.unit_id,
       w.specialty_code::text specialty_code,w.domain_code::text domain_code,v.action::text state,v.to_state::text detail,
       (1)::numeric amount,v.acted_at occurred,v.acted_at received,
       w.doc_no::text reference,w.id parent_id,'WO'::text doc_type,w.id doc_id,'maint:wo:view'::text permission,w.location_id
from maint.work_order w join asset.install_hist h on h.id=w.installation_id and h.equipment_id=w.equipment_id
join asset.location l on l.id=h.location_id join maint.wo_action v on v.wo_id=w.id;

create or replace view report.v_wo_cost as
select 'COST'::text kind,v.id source_id,w.equipment_id,w.owner_org_id,l.unit_id,
       w.specialty_code::text specialty_code,w.domain_code::text domain_code,w.status::text state,v.version::text detail,
       (v.proof->>'actualCost')::numeric amount,w.closed_at occurred,v.acted_at received,
       w.doc_no::text reference,w.id parent_id,'WO'::text doc_type,w.id doc_id,'maint:wo:cost'::text permission,w.location_id
from maint.work_order w join asset.install_hist h on h.id=w.installation_id and h.equipment_id=w.equipment_id
join asset.location l on l.id=h.location_id join lateral (
    select id,version,proof,acted_at from maint.wo_execution
    where wo_id=w.id and action='complete' order by version desc limit 1
) v on true where w.status='CLOSED' and w.closed_at is not null;

create or replace view report.v_trial_source as
select * from report.v_wo_action
union all
select * from report.v_wo_cost
union all
select * from report.v_equipment
union all
select * from report.v_install
union all
select * from report.v_runtime_monthly
union all
select * from report.v_work_order
union all
select * from report.v_execution
union all
select * from report.v_insp_leak_monthly
union all
select * from report.v_insp_task
union all
select * from report.v_anomaly
union all
select * from report.v_pm_due
union all
select * from report.v_pm_plan_item
union all
select * from report.v_pm_lube_record
union all
select * from report.v_compliance_task;

revoke all on report.v_trial_source from public,eam_app;
grant select on report.v_trial_source to eam_app;
