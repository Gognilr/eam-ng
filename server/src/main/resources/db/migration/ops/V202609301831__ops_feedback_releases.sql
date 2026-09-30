create table sys.ops_release (
    id uuid primary key default uuidv7(),created_at timestamptz not null default now(),created_by uuid,
    updated_at timestamptz,updated_by uuid,version integer not null default 0,
    release_order bigint generated always as identity unique,
    release_version varchar(20) not null,build_time timestamptz,git_commit varchar(40),
    first_started_at timestamptz not null,previous_version varchar(20)
);
create index ix_ops_release_started on sys.ops_release(first_started_at desc,id desc);
create table sys.ops_feedback (
    id uuid primary key default uuidv7(),created_at timestamptz not null default now(),created_by uuid,
    updated_at timestamptz,updated_by uuid,version integer not null default 0,
    user_id uuid not null,channel varchar(8) not null,device_id uuid,route varchar(300),app_version varchar(20),
    description text not null,screenshot_file_id uuid,client_log jsonb,status varchar(10) not null default 'NEW',
    resolution text,handled_by uuid,
    constraint ck_ops_feedback_channel check(channel in ('WEB','APP')),
    constraint ck_ops_feedback_status check(status in ('NEW','ACCEPTED','RESOLVED','REJECTED'))
);
create index ix_ops_feedback_status on sys.ops_feedback(status,created_at desc);
create index ix_ops_feedback_user on sys.ops_feedback(user_id,created_at desc);
