-- WP-1.0：只追加审计日志、哈希链与日摘要（P4）。
create table sys.aud_log (
    id uuid not null default uuidv7(),
    logged_at timestamptz not null default now(),
    category varchar(16) not null,
    action varchar(64) not null,
    module_code varchar(32) not null,
    doc_type varchar(40),
    doc_id uuid,
    operator_id uuid,
    operator_name varchar(50),
    device_id uuid,
    ip varchar(45),
    summary varchar(500) not null,
    detail jsonb,
    prev_hash char(64),
    hash char(64),
    sealed_at timestamptz,
    primary key (id, logged_at)
) partition by range (logged_at);

create table sys.aud_log_default partition of sys.aud_log default;
create index ix_aud_log_doc on sys.aud_log (doc_type, doc_id);
create index ix_aud_log_operator on sys.aud_log (operator_id, logged_at);
create index ix_aud_log_unsealed on sys.aud_log (sealed_at) where sealed_at is null;

create table sys.aud_digest (
    day date primary key,
    record_count integer not null,
    last_hash char(64) not null,
    created_at timestamptz not null default now()
);
