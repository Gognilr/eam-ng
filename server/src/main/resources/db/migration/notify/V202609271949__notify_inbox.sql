-- WP-1.0：站内消息存储（P4）。
create table sys.ntf_message (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null,
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    recipient_id uuid not null references sys.iam_user(id),
    event_code varchar(100) not null,
    category varchar(10) not null,
    rule_id uuid,
    title varchar(200) not null,
    body text,
    doc_type varchar(40),
    doc_id uuid,
    merge_key varchar(200),
    merged_count integer not null default 1,
    ack_required boolean not null default false,
    acked_at timestamptz,
    read_at timestamptz,
    handled_at timestamptz,
    escalation_level integer not null default 0
);

create index ix_ntf_message_recipient
    on sys.ntf_message (recipient_id, read_at, created_at desc);
create index ix_ntf_message_doc on sys.ntf_message (doc_type, doc_id);
