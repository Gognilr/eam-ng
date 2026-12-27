-- B04 §7.2 来源与工单分别保存。无客户提供的人员、规则或状态字段。
alter table maint.work_order add column exec_contractor_id uuid;
grant update(exec_contractor_id) on maint.work_order to eam_app;
create table maint.wo_source_draft (
    id uuid primary key default uuidv7(), created_at timestamptz not null, created_by uuid not null,
    updated_at timestamptz not null, updated_by uuid not null, version integer not null default 0,
    anomaly_id uuid not null, branch_id uuid not null unique, occurrence_id uuid not null,
    original jsonb not null, confirmed jsonb, confirmed_by uuid, wo_id uuid unique references maint.work_order(id),
    check ((wo_id is null)=(confirmed is null) and (wo_id is null)=(confirmed_by is null))
);
create index ix_wo_draft_origin on maint.wo_source_draft(anomaly_id,occurrence_id);
create table maint.wo_request (
    request_id uuid primary key, actor uuid not null, device_id uuid, digest varchar(64) not null,
    wo_id uuid not null, applied_version integer not null, received_at timestamptz not null,
    foreign key(wo_id,applied_version) references maint.wo_action(wo_id,version)
);
create table maint.wo_report_photo (
    wo_id uuid not null references maint.work_order(id), file_id uuid primary key, sha256 varchar(64)
);
create index ix_wo_report_photo on maint.wo_report_photo(wo_id);
revoke all on maint.wo_source_draft,maint.wo_request,maint.wo_report_photo from public,eam_app;
grant select,insert on maint.wo_source_draft,maint.wo_request,maint.wo_report_photo to eam_app;
grant update(updated_at,updated_by,version,confirmed,confirmed_by,wo_id) on maint.wo_source_draft to eam_app;

alter table maint.work_order add column remind_before_min integer check(remind_before_min>=0);
grant update(remind_before_min) on maint.work_order to eam_app;
create table maint.wo_sla_notice (
    id uuid primary key default uuidv7(), wo_id uuid not null references maint.work_order(id),
    submit_version integer not null, subject varchar(16) not null, due_at timestamptz not null,
    phase varchar(16) not null, requested_at timestamptz not null,
    foreign key(wo_id,submit_version) references maint.wo_action(wo_id,version),
    unique(wo_id,submit_version,subject,due_at,phase)
);
revoke all on maint.wo_sla_notice from public,eam_app;
grant select,insert on maint.wo_sla_notice to eam_app;
create index ix_wo_desk on maint.work_order(updated_at desc,id);
create index ix_wo_take on maint.work_order(exec_org_id,status);
