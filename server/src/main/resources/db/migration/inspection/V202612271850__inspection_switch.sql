create table inspection.switch_record (
    id uuid primary key default uuidv7(), created_at timestamptz not null, created_by uuid not null,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    task_id uuid not null unique references inspection.task, task_version integer not null,
    op_id uuid not null unique, person_id uuid not null, device_id uuid not null,
    task_point_id uuid references inspection.task_point, occurred_at timestamptz not null,
    timing varchar(20) not null, outgoing uuid not null, incoming uuid not null, check(outgoing<>incoming),
    out_version integer not null, in_version integer not null, before_out varchar(24) not null,
    before_in varchar(24) not null, after_out varchar(24) not null, after_in varchar(24) not null
);
revoke all on inspection.switch_record from public;
do $$ begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant select, insert on inspection.switch_record to eam_app;
    end if;
end $$;
