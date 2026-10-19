-- WP-1.11：通知规则、模板、投递、偏好与幂等记录。
create table sys.ntf_template (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid references sys.iam_user(id),
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid references sys.iam_user(id),
    version integer not null default 0,
    code varchar(64) not null unique,
    title_tpl varchar(200) not null,
    body_tpl text not null,
    masked_tpl varchar(300)
);

create table sys.ntf_rule (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid references sys.iam_user(id),
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid references sys.iam_user(id),
    version integer not null default 0,
    event_code varchar(100) not null,
    name varchar(100) not null,
    condition jsonb,
    recipients jsonb not null,
    channels varchar(10)[] not null,
    advance_days integer[],
    frequency varchar(16) not null default 'ONCE',
    repeat_minutes integer,
    escalation jsonb,
    ack_required boolean not null default false,
    respect_quiet boolean not null default true,
    template_code varchar(64) not null references sys.ntf_template(code),
    merge_key_expr varchar(100),
    enabled boolean not null default true,
    constraint ck_ntf_rule_frequency check (frequency in ('ONCE', 'DAILY_DIGEST', 'REPEAT')),
    constraint ck_ntf_rule_repeat check (
        (frequency = 'REPEAT' and repeat_minutes > 0)
        or (frequency <> 'REPEAT' and repeat_minutes is null)
    )
);

create index ix_ntf_rule_event_enabled on sys.ntf_rule (event_code, enabled);

create table sys.ntf_delivery (
    id uuid not null default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid references sys.iam_user(id),
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid references sys.iam_user(id),
    version integer not null default 0,
    message_id uuid not null references sys.ntf_message(id),
    channel varchar(10) not null,
    status varchar(12) not null default 'PENDING',
    scheduled_at timestamptz not null,
    sent_at timestamptz,
    attempts integer not null default 0,
    error varchar(300),
    primary key (id, created_at),
    constraint ck_ntf_delivery_channel check (channel in ('INAPP', 'BROWSER', 'APP', 'DINGTALK')),
    constraint ck_ntf_delivery_status check (
        status in ('PENDING', 'DEFERRED', 'SENT', 'FAILED', 'SKIPPED')
    )
) partition by range (created_at);

create table sys.ntf_delivery_default partition of sys.ntf_delivery default;
create index ix_ntf_delivery_due on sys.ntf_delivery (status, scheduled_at);
create index ix_ntf_delivery_message on sys.ntf_delivery (message_id);

create table sys.ntf_user_pref (
    user_id uuid not null references sys.iam_user(id),
    category varchar(10) not null,
    channels varchar(10)[] not null,
    created_at timestamptz not null default current_timestamp,
    created_by uuid references sys.iam_user(id),
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid references sys.iam_user(id),
    version integer not null default 0,
    primary key (user_id, category),
    constraint ck_ntf_user_pref_category check (category in ('DUE', 'RESULT'))
);

create table sys.ntf_event_receipt (
    event_id uuid primary key,
    event_code varchar(100) not null,
    payload_sha256 char(64) not null,
    received_at timestamptz not null
);

create table sys.ntf_message_doc (
    message_id uuid not null references sys.ntf_message(id),
    doc_type varchar(40) not null,
    doc_id uuid not null,
    primary key (message_id, doc_type, doc_id)
);

create unique index ux_ntf_message_merge
    on sys.ntf_message (recipient_id, event_code, merge_key)
    where merge_key is not null and handled_at is null;

create index ix_ntf_message_unhandled_doc
    on sys.ntf_message (doc_type, doc_id, event_code)
    where handled_at is null;
