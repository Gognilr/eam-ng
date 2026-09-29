create table sys.sch_rule (
    id uuid primary key default uuidv7(),
    owner_type varchar(40) not null,
    owner_id uuid not null,
    object_type varchar(20),
    object_id uuid,
    trigger_kind varchar(16) not null,
    cycle_mode varchar(10) not null,
    interval_value integer,
    interval_unit varchar(8),
    calendar_spec jsonb,
    runtime_interval_hours numeric(10,1),
    advance_runtime_hours numeric(12,1) not null default 0,
    advance_days integer not null,
    anchor_date date,
    last_planned_date date,
    last_done_at timestamptz,
    last_done_runtime numeric(12,1),
    next_due_date date,
    next_due_runtime numeric(12,1),
    paused boolean not null default false,
    pause_reason varchar(200),
    enabled boolean not null default true,
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    constraint ux_sch_rule_owner unique (owner_type, owner_id),
    constraint ck_sch_rule_trigger check (trigger_kind in ('TIME', 'RUNTIME', 'TIME_OR_RUNTIME')),
    constraint ck_sch_rule_cycle_mode check (cycle_mode in ('FLOATING', 'FIXED')),
    constraint ck_sch_rule_advance_days check (advance_days >= 0),
    constraint ck_sch_rule_advance_runtime check (advance_runtime_hours >= 0),
    constraint fk_sch_rule_created_by foreign key (created_by)
        references sys.iam_user (id) on delete restrict,
    constraint fk_sch_rule_updated_by foreign key (updated_by)
        references sys.iam_user (id) on delete restrict
);

create index ix_sch_rule_enabled_paused_date
    on sys.sch_rule (enabled, paused, next_due_date);
create index ix_sch_rule_object on sys.sch_rule (object_type, object_id);

create table sys.sch_due (
    id uuid primary key default uuidv7(),
    rule_id uuid not null,
    due_date date,
    due_runtime numeric(12,1),
    status varchar(12) not null default 'UPCOMING',
    generated_doc_type varchar(40),
    generated_doc_id uuid,
    generated_at timestamptz,
    done_at timestamptz,
    on_time boolean,
    deferred_to date,
    defer_count integer not null default 0,
    remark varchar(300),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    constraint ck_sch_due_status check (status in ('UPCOMING', 'GENERATED', 'DONE', 'DEFERRED', 'SKIPPED', 'CANCELLED')),
    constraint ck_sch_due_target check (due_date is not null or due_runtime is not null),
    constraint fk_sch_due_rule foreign key (rule_id)
        references sys.sch_rule (id) on delete restrict,
    constraint fk_sch_due_created_by foreign key (created_by)
        references sys.iam_user (id) on delete restrict,
    constraint fk_sch_due_updated_by foreign key (updated_by)
        references sys.iam_user (id) on delete restrict
);

create unique index ux_sch_due_rule_target
    on sys.sch_due (rule_id, due_date, due_runtime) nulls not distinct;
create index ix_sch_due_rule_status on sys.sch_due (rule_id, status);
create index ix_sch_due_status_date on sys.sch_due (status, due_date);

create table sys.sch_job_log (
    id uuid primary key default uuidv7(),
    job_code varchar(64) not null,
    started_at timestamptz not null,
    finished_at timestamptz,
    status varchar(10) not null,
    items integer,
    message varchar(1000),
    manual boolean not null default false,
    constraint ck_sch_job_log_status check (status in ('RUNNING', 'OK', 'FAILED', 'SKIPPED'))
);

create index ix_sch_job_log_code_started
    on sys.sch_job_log (job_code, started_at desc);
