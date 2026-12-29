create table maint.wo_maintenance(
 wo_id uuid primary key references maint.work_order(id),source_key uuid unique not null,
 original jsonb not null,created_at timestamptz not null,created_by uuid not null
);
alter table maint.work_order add column backlog_id uuid;
revoke all on maint.wo_maintenance from public,eam_app;
grant select,insert on maint.wo_maintenance to eam_app;
grant update(backlog_id) on maint.work_order to eam_app;
