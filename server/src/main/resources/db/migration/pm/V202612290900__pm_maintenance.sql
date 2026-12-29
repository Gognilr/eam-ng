-- 分区各自按单据种类唯一。内容为受版本约束的结构化快照，来源、原始到期和承担单独立索引。
create schema if not exists pm;
create table pm.entry (
 kind varchar(20) not null,id uuid not null default uuidv7(),created_at timestamptz not null,created_by uuid not null,
 updated_at timestamptz not null,updated_by uuid,version integer not null default 0,owner_org_id uuid not null,
 specialty_code text,domain_code text,equipment_id uuid,unit_id uuid,parent_id uuid,source_key text not null,
 title text not null,status text not null,body jsonb not null check(jsonb_typeof(body)='object'),
 original_date date,original_hours numeric,planned_date date,finish_date date,wo_id uuid,assigned_to uuid,
 primary key(kind,id),unique(kind,source_key)
) partition by list(kind);
create table pm.backlog_item partition of pm.entry for values in ('BACKLOG');
create table pm.maint_plan partition of pm.entry for values in ('PLAN');
create table pm.plan_item partition of pm.entry for values in ('ITEM');
create table pm.plan_change partition of pm.entry for values in ('PLAN_CHANGE');
create table pm.exec_capacity partition of pm.entry for values in ('CAPACITY');
create table pm.procedure_version partition of pm.entry for values in ('PROC');
create table pm.pm_standard partition of pm.entry for values in ('STANDARD');
create table pm.pm_assignment partition of pm.entry for values in ('APPLICATION');
create table pm.due partition of pm.entry for values in ('DUE');
create table pm.deferral partition of pm.entry for values in ('PM_DEFERRAL');
create table pm.oil_product partition of pm.entry for values in ('OIL');
create table pm.lube_point partition of pm.entry for values in ('POINT');
create table pm.lube_record partition of pm.entry for values in ('RECORD');

create index ix_pm_parent on pm.entry(parent_id,kind,status);
create index ix_pm_equipment on pm.entry(equipment_id,kind,status);
create index ix_pm_order on pm.entry(wo_id) where wo_id is not null;
create index ix_pm_owner on pm.entry(owner_org_id,kind,status,planned_date);
create unique index ux_pm_proc_live on pm.procedure_version(parent_id,(body#>>'{work,level}')) where status='PUBLISHED';
create unique index ux_pm_proc_edit on pm.procedure_version(parent_id,(body#>>'{work,level}')) where status in ('DRAFT','PENDING_APPROVAL','SCHEDULED');
create unique index ux_pm_application on pm.pm_assignment(equipment_id,(body->>'point'),(body->>'title')) where status<>'REPLACED';
create unique index ux_pm_lube on pm.lube_point(equipment_id,(body->>'point')) where status='ACTIVE';
create table pm.history (
 id uuid primary key default uuidv7(),kind text not null,subject uuid not null,version int not null,
 actor uuid,at_time timestamptz not null,action text not null,snapshot jsonb not null,unique(kind,subject,version)
);
create table pm.review (
 instance_id uuid primary key,kind text not null,subject uuid not null,submitted_version integer not null,
 rule_id uuid not null,completion_id uuid,result text,created_at timestamptz not null,created_by uuid not null,
 unique(kind,subject,submitted_version)
);
create table pm.notice(subject uuid not null,topic text not null,recipient uuid not null,created_at timestamptz not null,
 primary key(subject,topic,recipient));
create table pm.receipt(op_id uuid primary key,actor uuid not null,device_id uuid,subject uuid not null,
 kind text not null,request jsonb not null,created_at timestamptz not null);
revoke all on schema pm from public;
grant usage on schema pm to eam_app;
revoke all on all tables in schema pm from public,eam_app;
grant select,insert,update on pm.entry,pm.review to eam_app;
grant select,insert on pm.history,pm.receipt,pm.notice to eam_app;
grant select on all tables in schema pm to eam_app;
