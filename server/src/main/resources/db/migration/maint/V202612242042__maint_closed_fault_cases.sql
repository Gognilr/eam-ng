-- Q-653 案例引用通过验收的最后一轮，不能因验收重放重复沉淀。
alter table maint.work_order add column response_on_time boolean, add column finish_on_time boolean;
grant update(response_on_time,finish_on_time) on maint.work_order to eam_app;
create table maint.fault_case (
 id uuid primary key default uuidv7(), created_at timestamptz not null, created_by uuid not null,
 updated_at timestamptz not null, updated_by uuid not null, version integer not null default 0,
 source_wo_id uuid not null unique references maint.work_order(id), source_wo_no varchar(40) not null,
 completion_id uuid not null unique references maint.wo_execution(id), equipment_id uuid not null, class_id uuid not null,
 title varchar(200) not null, phenomenon text not null, cause text, measure text, parts jsonb, photo_ids uuid[],
 status varchar(10) not null default 'CANDIDATE' check(status in ('CANDIDATE','APPROVED','ARCHIVED')),
 typical boolean not null default false, reviewer_id uuid, reviewed_at timestamptz, tags varchar(40)[],
 check(not typical or status='APPROVED')
);
create index ix_fault_case_class_status on maint.fault_case(class_id,status);
revoke all on maint.fault_case from public,eam_app;
grant select,insert on maint.fault_case to eam_app;
