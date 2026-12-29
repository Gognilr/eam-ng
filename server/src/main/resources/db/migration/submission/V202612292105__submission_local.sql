create schema if not exists submission;
revoke all on schema submission from public;
grant usage on schema submission to eam_app;
create table submission.channel (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    code text unique not null, name text not null, protocol text not null check(protocol='HTTP_JSON'),
    enabled boolean not null default false, fault boolean not null default false
);
revoke all on submission.channel from public, eam_app;
grant select, insert, update on submission.channel to eam_app;
create table submission.mapping (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    channel_id uuid not null references submission.channel, kind text not null, trigger_kind text not null,
    interval_minutes int,enabled boolean not null default false, fields jsonb not null, next_at timestamptz,
    watermark timestamptz,unique(channel_id,kind,trigger_kind)
);
revoke all on submission.mapping from public, eam_app;
grant select, insert, update on submission.mapping to eam_app;
create table submission.job (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    mapping_id uuid not null references submission.mapping, trigger_kind text not null,revision int not null,
    status text not null,success int not null default 0,failed int not null default 0, watermark timestamptz,finished_at timestamptz
);
revoke all on submission.job from public, eam_app;
grant select, insert, update on submission.job to eam_app;
create table submission.record (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    mapping_id uuid not null references submission.mapping,source_key uuid not null, last_job_id uuid references submission.job,
    status text not null,attempts int not null default 0,last_hash text,attempt_hash text,external_id text,
    last_error text,next_at timestamptz,unique(mapping_id,source_key)
);
revoke all on submission.record from public, eam_app;
grant select, insert, update on submission.record to eam_app;
create table submission.attempt (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    record_id uuid not null references submission.record,job_id uuid not null references submission.job,
    source_version int not null,action text not null,status text not null,digest text not null,receipt text,unique(record_id,job_id)
);
revoke all on submission.attempt from public, eam_app;
grant select, insert, update on submission.attempt to eam_app;
revoke update on submission.attempt from eam_app;
create index ix_submission_retry on submission.record(next_at) where status='FAILED';
