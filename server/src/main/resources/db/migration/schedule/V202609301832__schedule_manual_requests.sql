create table sys.sch_manual_request (
    id uuid primary key default uuidv7(),created_at timestamptz not null default now(),created_by uuid,
    updated_at timestamptz,updated_by uuid,version integer not null default 0,
    job_code varchar(64) not null,actor_id uuid not null,status varchar(10) not null default 'PENDING',consumed_at timestamptz,
    constraint ck_sch_manual_status check(status in ('PENDING','CONSUMED'))
);
create unique index ux_sch_manual_pending on sys.sch_manual_request(job_code) where status='PENDING';
