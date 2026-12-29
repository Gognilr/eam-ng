create table maint.wo_outsource (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid,
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid,
    version integer not null default 0,
    wo_id uuid not null references maint.work_order, action_id uuid not null unique references maint.wo_action,
    equipment_id uuid not null,installation_id uuid not null,company_id uuid not null,expected_back date not null,
    pass_id uuid not null unique,status varchar(20) not null,reminded_at timestamptz,returned_at timestamptz,return_check text
);
revoke all on maint.wo_outsource from public, eam_app;
grant select, insert, update on maint.wo_outsource to eam_app;

create table maint.wo_outsource_receipt (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid,
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid,
    version integer not null default 0,
    outsource_id uuid not null references maint.wo_outsource,move_id uuid unique not null,direction varchar(8) not null,
    occurred_at timestamptz not null, status_at timestamptz, applied_at timestamptz, unique(outsource_id,direction)
);
revoke all on maint.wo_outsource_receipt from public, eam_app;
grant select, insert, update on maint.wo_outsource_receipt to eam_app;

create index ix_outsource_work on maint.wo_outsource(wo_id,status);
