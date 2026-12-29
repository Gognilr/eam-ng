create table maint.wo_rectification (
    id uuid primary key default uuidv7(), created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0, wo_id uuid not null unique references maint.work_order,hazard_id uuid not null,hazard_version integer not null,
    unique(hazard_id,hazard_version)
);
revoke all on maint.wo_rectification from public;
grant select,insert on maint.wo_rectification to eam_app;
