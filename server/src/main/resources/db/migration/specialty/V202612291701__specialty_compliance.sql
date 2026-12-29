create schema if not exists specialty;
insert into sys.cfg_feature_flag(code,module_code,name,enabled,description)
values('specialty.se-overdue-ban','specialty','特种设备逾期禁用',false,'只处理已核准的适用项目，关闭时仅提醒')
on conflict(code) do nothing;
create table specialty.cycle_policy(
 id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid not null,
 updated_at timestamptz not null,updated_by uuid not null,version integer not null default 0,
 class_id uuid not null,owner_org_id uuid not null,specialty_code text not null,domain_code text not null,
 item_type text not null,sub_type text not null,definition jsonb not null,
 unique(class_id,owner_org_id,specialty_code,domain_code,item_type,sub_type)
);
create table specialty.compliance_item(
 id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid not null,
 updated_at timestamptz not null,updated_by uuid not null,version integer not null default 0,
 equipment_id uuid not null,equipment_code text not null,equipment_name text not null,class_id uuid not null,
 location_id uuid,unit_id uuid,owner_org_id uuid not null,specialty_code text not null,domain_code text not null,
 registration_id uuid,register_code text,registration_version integer,policy_id uuid references specialty.cycle_policy(id),
 item_type text not null,sub_type text not null,definition jsonb not null,resp_org_id uuid not null,
 meter_no text unique,rule_id uuid unique,next_due date,enabled boolean not null,
 unique(equipment_id,item_type,sub_type)
);
create unique index ux_meter_equipment on specialty.compliance_item(equipment_id) where item_type='METER_VERIFY';
create index ix_compliance_owner on specialty.compliance_item(owner_org_id,specialty_code,domain_code);
create table specialty.compliance_task(
 id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid not null,
 updated_at timestamptz not null,updated_by uuid not null,version integer not null default 0,
 owner_org_id uuid not null,specialty_code text not null,domain_code text not null,
 item_id uuid not null references specialty.compliance_item(id),due_id uuid unique,due_date date not null,
 status text not null,backlog_id uuid,check_id uuid,work_order_id uuid,agency text,started_at timestamptz,
 completed_on date,on_time boolean,send_status text,unique(item_id,due_date)
);
create unique index ux_compliance_open on specialty.compliance_task(item_id) where status not in ('DONE','CANCELLED');
create index ix_compliance_due on specialty.compliance_task(due_date,status);
create table specialty.result_version(
 id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid not null,
 task_id uuid not null references specialty.compliance_task(id),revision integer not null,
 action text not null,conclusion text,inspected_on date,valid_until date,report_no text,
 file_id uuid,label_code text,payload jsonb not null,unique(task_id,revision)
);
create unique index ux_compliance_certificate on specialty.result_version(file_id) where file_id is not null;
create table specialty.rad_source(
 id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid not null,
 updated_at timestamptz not null,updated_by uuid not null,version integer not null default 0,
 equipment_id uuid not null unique,location_id uuid not null,source_no text not null unique,description text not null
);
create table specialty.receipt(
 op_id uuid primary key,actor uuid not null,device_id uuid,subject uuid not null,action text not null,request jsonb not null,created_at timestamptz not null
);
create table specialty.reminder(task_id uuid not null,day date not null,topic text not null,primary key(task_id,day,topic));
revoke all on schema specialty from public;
grant usage on schema specialty to eam_app;
revoke all on all tables in schema specialty from public,eam_app;
grant select,insert on all tables in schema specialty to eam_app;
grant update on specialty.compliance_item,specialty.compliance_task,specialty.cycle_policy,specialty.rad_source to eam_app;
