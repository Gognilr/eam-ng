create table inspection.special_template (
    id uuid primary key default uuidv7(), created_at timestamptz not null, created_by uuid not null,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    owner_org_id uuid not null, name varchar(100) not null, items jsonb not null
);
create table inspection.special_check (
    id uuid primary key default uuidv7(), created_at timestamptz not null, created_by uuid not null,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    template_id uuid not null references inspection.special_template,
    scope_kind varchar(16) not null, scope_id uuid not null, due_at timestamptz not null,
    checkpoint_id uuid references inspection.checkpoint, checkpoint_version integer, closed_at timestamptz
);
create table inspection.special_subtask (
    id uuid primary key default uuidv7(), created_at timestamptz not null, created_by uuid not null,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    check_id uuid not null references inspection.special_check, org_id uuid not null,
    sync_seq bigint not null, overdue_notified_at timestamptz, unique(check_id,org_id)
);
create trigger tr_special_seq before insert or update on inspection.special_subtask
    for each row execute function sys.touch_sync_seq();
create table inspection.special_record (
    id uuid primary key default uuidv7(), created_at timestamptz not null, created_by uuid not null,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    subtask_id uuid not null references inspection.special_subtask, seq integer not null,
    result varchar(8) not null check (result in ('OK','ISSUE','NA')), note varchar(500),
    person_id uuid not null, device_id uuid, equipment_id uuid, anomaly_id uuid references inspection.anomaly,
    occurred_at timestamptz not null, scanned boolean not null, photo_ids uuid[] not null, unique(subtask_id,seq)
);
create table inspection.care_unit (
    id uuid primary key default uuidv7(), created_at timestamptz not null, created_by uuid not null,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    equipment_id uuid not null unique, owner_org_id uuid not null, team jsonb not null, sync_seq bigint not null
);
create trigger tr_care_seq before insert or update on inspection.care_unit
    for each row execute function sys.touch_sync_seq();
create table inspection.care_record (
    id uuid primary key default uuidv7(), created_at timestamptz not null, created_by uuid not null,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    unit_id uuid not null references inspection.care_unit, unit_version integer not null,
    layer varchar(12) not null, person_id uuid not null, device_id uuid, occurred_at timestamptz not null,
    source varchar(20) not null, readings jsonb not null, unique(unit_id,layer,occurred_at)
);
alter table inspection.anomaly_branch add column hazard_version integer;
revoke all on inspection.special_template,inspection.special_check,inspection.special_subtask,
    inspection.special_record,inspection.care_unit,inspection.care_record from public;
do $$ begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant select,insert on inspection.special_template,inspection.special_check,inspection.special_subtask,
            inspection.special_record,inspection.care_unit,inspection.care_record to eam_app;
        grant update(updated_at,updated_by,version,closed_at) on inspection.special_check to eam_app;
        grant update(updated_at,updated_by,version,overdue_notified_at) on inspection.special_subtask to eam_app;
        grant update(updated_at,updated_by,version,team) on inspection.care_unit to eam_app;
    end if;
end $$;
