create table maint.project_progress (
    id uuid primary key default uuidv7(), wo_id uuid not null references maint.work_order(id),
    wo_version int not null, project_id uuid not null, subitem_id uuid not null,
    version int not null, created_at timestamptz not null, created_by uuid not null,
    day_reported date not null, percent integer not null check(percent between 0 and 99),
    unique(project_id,version)
);
create index ix_project_progress_order on maint.project_progress(wo_id,day_reported);
grant select,insert on maint.project_progress to eam_app;

create table maint.project_correction (
    id uuid primary key default uuidv7(),
    wo_id uuid not null unique references maint.work_order(id),
    project_id uuid not null, issue_id uuid not null unique,
    created_at timestamptz not null, created_by uuid not null
);
grant select,insert on maint.project_correction to eam_app;
