create table sys.ops_maintenance_notice (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null,
    created_by uuid not null references sys.iam_user(id) on delete restrict,
    updated_at timestamptz,
    updated_by uuid references sys.iam_user(id) on delete restrict,
    version integer not null default 0,
    title varchar(100) not null,
    planned_start_at timestamptz not null,
    expected_end_at timestamptz,
    expected_impact varchar(1000) not null,
    security_note varchar(1000) not null,
    notice_wait_minutes integer not null,
    status varchar(12) not null default 'ACTIVE',
    started_at timestamptz,
    ended_at timestamptz,
    constraint ck_ops_maintenance_notice_wait check (notice_wait_minutes between 1 and 120),
    constraint ck_ops_maintenance_notice_status check (status in ('ACTIVE', 'COMPLETED', 'CANCELLED')),
    constraint ck_ops_maintenance_notice_lifecycle check (
        (status = 'ACTIVE' and ended_at is null)
        or (status = 'COMPLETED' and started_at is not null and ended_at is not null)
        or (status = 'CANCELLED' and started_at is null and ended_at is not null)
    )
);

create unique index ux_ops_maintenance_notice_active
    on sys.ops_maintenance_notice(status) where status = 'ACTIVE';
create index ix_ops_maintenance_notice_started
    on sys.ops_maintenance_notice(started_at desc) where started_at is not null;
