-- WP-1.7：规则批量试算任务和脱敏差异结果（P2 1.5、1.7）。
create table sys.rule_simulation_job (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    rule_type_code varchar(64) not null,
    draft_version_id uuid not null references sys.rule_set_version(id),
    current_version_id uuid not null references sys.rule_set_version(id),
    lookback_months integer not null,
    status varchar(16) not null default 'PENDING',
    scanned_count bigint not null default 0,
    difference_count bigint not null default 0,
    error_summary varchar(500),
    started_at timestamptz,
    completed_at timestamptz,
    constraint ck_rule_simulation_job_status
        check (status in ('PENDING', 'RUNNING', 'COMPLETED', 'FAILED')),
    constraint ck_rule_simulation_job_lookback check (lookback_months > 0),
    constraint ck_rule_simulation_job_counts check (scanned_count >= 0 and difference_count >= 0)
);

create index ix_rule_simulation_job_pending
    on sys.rule_simulation_job (created_at, id)
    where status = 'PENDING';

create table sys.rule_simulation_result (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    job_id uuid not null references sys.rule_simulation_job(id),
    doc_type varchar(40) not null,
    doc_id uuid not null,
    current_matched_row_ids uuid[] not null,
    draft_matched_row_ids uuid[] not null,
    current_outputs jsonb not null,
    draft_outputs jsonb not null,
    constraint ux_rule_simulation_result unique (job_id, doc_type, doc_id)
);
