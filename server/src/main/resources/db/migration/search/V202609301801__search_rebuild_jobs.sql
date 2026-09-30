create table sys.srch_rebuild_job (
    id uuid primary key default uuidv7(),created_at timestamptz not null default now(),created_by uuid not null,
    updated_at timestamptz,updated_by uuid,version integer not null default 0,
    status varchar(16) not null,indexed_count integer,finished_at timestamptz,
    constraint ck_srch_rebuild_job_status check(status in ('RUNNING','DONE','FAILED'))
);
