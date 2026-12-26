-- Q-643 规则版本和受理原件随工单保存。配置由业务责任方提供，本迁移不默认派工或授权。
create schema if not exists maint;
create table maint.wo_type (
 code varchar(32) primary key,default_priority varchar(32) not null,number_rule_code varchar(64) not null,enabled boolean not null
);
create table maint.exec_unit (
 org_id uuid not null,specialty_code varchar(32) not null,enabled boolean not null,
 primary key(org_id,specialty_code)
);
create table maint.work_order (
 id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid not null,
 updated_at timestamptz not null,updated_by uuid not null,version integer not null default 0,
 doc_no varchar(40) unique not null,status varchar(24) not null,wo_type_code varchar(32) not null references maint.wo_type(code),
 priority_code varchar(32) not null,source_type varchar(16) not null,applicant_id uuid not null,applicant_org_id uuid not null,
 equipment_id uuid not null,location_id uuid not null,installation_id uuid not null,occurred_at timestamptz not null,
 equipment_code varchar(80) not null,tag_no varchar(100) not null,owner_org_id uuid not null,specialty_code varchar(32) not null,domain_code varchar(32) not null,
 pinned jsonb not null,symptom varchar(500) not null,est_cost_total numeric(18,2),repair_mode varchar(10),need_shutdown boolean,
 exec_org_id uuid,dispatcher_id uuid,executor_id uuid,submitted_at timestamptz,response_due_at timestamptz,finish_due_at timestamptz,taken_at timestamptz,
 check(occurred_at<=created_at and (est_cost_total is null or est_cost_total>=0))
);
create index ix_wo_device on maint.work_order(equipment_id,created_at desc);
create index ix_wo_owner on maint.work_order(owner_org_id,status);
create table maint.wo_action (
 id uuid primary key default uuidv7(),wo_id uuid not null references maint.work_order(id),
 version integer not null,action varchar(40) not null,actor uuid,acted_at timestamptz not null,
 from_state varchar(24),to_state varchar(24) not null,details jsonb not null,unique(wo_id,version)
);
revoke all on schema maint from public;
grant usage on schema maint to eam_app;
revoke all on maint.work_order,maint.wo_type,maint.exec_unit,maint.wo_action from public,eam_app;
grant select on maint.wo_type,maint.exec_unit to eam_app;
grant select,insert on maint.wo_action,maint.work_order to eam_app;
grant update(updated_at,updated_by,version,status,symptom,est_cost_total,repair_mode,need_shutdown,exec_org_id,dispatcher_id,executor_id,submitted_at,response_due_at,finish_due_at,taken_at) on maint.work_order to eam_app;

create table maint.wo_approval(
 wo_id uuid not null references maint.work_order(id),version int not null,instance_id uuid unique not null,
 primary key(wo_id,version)
);
revoke all on maint.wo_approval from public,eam_app;
grant select,insert on maint.wo_approval to eam_app;
