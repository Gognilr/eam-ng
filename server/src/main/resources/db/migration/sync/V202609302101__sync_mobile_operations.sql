-- WP-1.15：移动同步序列、墓碑、终端状态和不可变操作结果（P4 6）。
create sequence if not exists sys.sync_seq;

create or replace function sys.touch_sync_seq() returns trigger language plpgsql as $$
begin
    perform pg_advisory_xact_lock(hashtextextended('sys.sync_seq', 0));
    new.sync_seq := nextval('sys.sync_seq');
    return new;
end $$;

create table sys.syn_tombstone (
    id uuid primary key default uuidv7(),
    dataset_code varchar(64) not null,
    entity_id uuid not null,
    sync_seq bigint not null default nextval('sys.sync_seq'),
    created_at timestamptz not null default now()
);

create index ix_syn_tombstone_dataset_seq on sys.syn_tombstone (dataset_code, sync_seq);
create index ix_syn_tombstone_created_at on sys.syn_tombstone (created_at);

create or replace function sys.record_sync_tombstone() returns trigger language plpgsql as $$
begin
    perform pg_advisory_xact_lock(hashtextextended('sys.sync_seq', 0));
    insert into sys.syn_tombstone (dataset_code, entity_id) values (tg_argv[0], old.id);
    return old;
end $$;

create table sys.syn_op_log (
    op_id uuid primary key,
    device_id uuid not null references sys.iam_device(id),
    user_id uuid references sys.iam_user(id),
    request_sha256 varchar(64) not null,
    op_type varchar(64) not null,
    entity_id uuid,
    device_seq bigint not null,
    auth_method varchar(16) not null,
    device_time timestamptz not null,
    received_at timestamptz not null default now(),
    status varchar(10) not null,
    code varchar(40),
    message varchar(300),
    time_suspect boolean not null default false,
    constraint ck_syn_op_log_status check (status in ('APPLIED', 'REJECTED'))
);

create index ix_syn_op_log_device_received on sys.syn_op_log (device_id, received_at desc);
create index ix_syn_op_log_entity on sys.syn_op_log (entity_id);

create table sys.syn_device_state (
    device_id uuid primary key references sys.iam_device(id),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    last_pull_at timestamptz,
    last_push_at timestamptz,
    cursors jsonb,
    pending_ops integer not null default 0,
    pending_files integer not null default 0,
    conflicts integer not null default 0,
    app_version varchar(20),
    constraint ck_syn_device_state_counts check (
        pending_ops >= 0 and pending_files >= 0 and conflicts >= 0
    )
);
