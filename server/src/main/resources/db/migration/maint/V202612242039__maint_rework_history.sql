-- Q-652 旧工单的原始统计口径未知，不根据今天的配置追认。
alter table maint.wo_type add column failure_counted boolean not null default false;
alter table maint.work_order
 add column failure_counted boolean,
 add column fault_part_name varchar(120),
 add column completed_at timestamptz,
 add column closed_at timestamptz,
 add column rework boolean not null default false,
 add column rework_of_wo_id uuid references maint.work_order(id),
 add constraint ck_wo_rework check (rework = (rework_of_wo_id is not null) and rework_of_wo_id is distinct from id);
create index ix_wo_fault_history on maint.work_order(equipment_id,closed_at desc,id desc)
 where status='CLOSED' and failure_counted;
grant update(fault_part_name,completed_at,closed_at,rework,rework_of_wo_id) on maint.work_order to eam_app;
