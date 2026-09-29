create table sys.itg_config (
    id uuid primary key default uuidv7(),
    code varchar(40) not null,
    name varchar(100) not null,
    owner_module varchar(32) not null,
    enabled boolean not null default false,
    mode varchar(20),
    params jsonb,
    secrets_enc text,
    status varchar(10) not null default 'UNKNOWN',
    consecutive_failures integer not null default 0,
    last_success_at timestamptz,
    last_failure_at timestamptz,
    last_test_at timestamptz,
    last_test_result varchar(300),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    constraint ux_itg_config_code unique (code),
    constraint ck_itg_config_status check (status in ('UNKNOWN', 'OK', 'DEGRADED', 'DOWN')),
    constraint fk_itg_config_created_by foreign key (created_by)
        references sys.iam_user (id) on delete restrict,
    constraint fk_itg_config_updated_by foreign key (updated_by)
        references sys.iam_user (id) on delete restrict
);

create table sys.itg_outbox (
    id uuid primary key default uuidv7(),
    integration_code varchar(40) not null,
    message_type varchar(64) not null,
    business_key varchar(100) not null,
    payload jsonb not null,
    doc_type varchar(40),
    doc_id uuid,
    status varchar(10) not null default 'PENDING',
    attempts integer not null default 0,
    next_attempt_at timestamptz not null default now(),
    last_error varchar(500),
    sent_at timestamptz,
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    constraint ck_itg_outbox_status check (status in ('PENDING', 'SENDING', 'SENT', 'FAILED', 'DEAD', 'ABANDONED')),
    constraint fk_itg_outbox_integration foreign key (integration_code)
        references sys.itg_config (code) on delete restrict,
    constraint fk_itg_outbox_created_by foreign key (created_by)
        references sys.iam_user (id) on delete restrict,
    constraint fk_itg_outbox_updated_by foreign key (updated_by)
        references sys.iam_user (id) on delete restrict
);

create index ix_itg_outbox_status_next_attempt
    on sys.itg_outbox (status, next_attempt_at);
create index ix_itg_outbox_business_order
    on sys.itg_outbox (integration_code, business_key, created_at, id);

create table sys.itg_log (
    id uuid not null default uuidv7(),
    logged_at timestamptz not null,
    integration_code varchar(40) not null,
    direction varchar(4) not null,
    operation varchar(64) not null,
    outbox_id uuid,
    request_summary jsonb,
    response_summary jsonb,
    http_status integer,
    duration_ms integer,
    success boolean not null,
    error varchar(500),
    primary key (id, logged_at),
    constraint ck_itg_log_direction check (direction in ('OUT', 'IN')),
    constraint fk_itg_log_config foreign key (integration_code)
        references sys.itg_config (code) on delete restrict
) partition by range (logged_at);

create table sys.itg_log_default partition of sys.itg_log default;
create index ix_itg_log_integration_logged
    on sys.itg_log (integration_code, logged_at desc);

create table sys.itg_recon_run (
    id uuid primary key default uuidv7(),
    integration_code varchar(40) not null,
    run_at timestamptz not null,
    status varchar(10) not null,
    diff_count integer not null default 0,
    diffs jsonb,
    resolved_at timestamptz,
    resolved_by uuid,
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    constraint ck_itg_recon_status check (status in ('OK', 'DIFF', 'FAILED')),
    constraint fk_itg_recon_config foreign key (integration_code)
        references sys.itg_config (code) on delete restrict,
    constraint fk_itg_recon_resolved_by foreign key (resolved_by)
        references sys.iam_user (id) on delete restrict,
    constraint fk_itg_recon_created_by foreign key (created_by)
        references sys.iam_user (id) on delete restrict,
    constraint fk_itg_recon_updated_by foreign key (updated_by)
        references sys.iam_user (id) on delete restrict
);

create index ix_itg_recon_run_at on sys.itg_recon_run (integration_code, run_at desc);
