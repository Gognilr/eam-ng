create table maint.wo_compliance(
 wo_id uuid primary key references maint.work_order(id),task_id uuid not null,source_version integer not null,
 unique(task_id,source_version)
);
revoke all on maint.wo_compliance from public,eam_app;
grant select,insert on maint.wo_compliance to eam_app;
