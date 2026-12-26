-- Q-656 实际停机和指定完工照片原件，普通日志保留原轮次，返工须新建记录。
create table maint.wo_completion_record(
 id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid not null,
 updated_at timestamptz not null,updated_by uuid not null,version integer not null default 0,
 wo_id uuid not null references maint.work_order(id),wo_version integer not null,
 round_id uuid not null references maint.wo_execution(id),equipment_id uuid not null,
 photo_id uuid not null,shutdown_start timestamptz not null,shutdown_end timestamptz not null,
 check(shutdown_start < shutdown_end and shutdown_end <= created_at),
 unique(wo_id,wo_version), foreign key(wo_id,wo_version) references maint.wo_action(wo_id,version)
);
revoke all on maint.wo_completion_record from public,eam_app;
grant select,insert on maint.wo_completion_record to eam_app;
