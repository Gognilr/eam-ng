-- WP-1.11/Q-168：保留发送快照与外部异步结果，不修改既有迁移。
alter table sys.ntf_message add column masked_body text;

create table sys.ntf_dingtalk_task (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid references sys.iam_user(id),
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid references sys.iam_user(id),
    version integer not null default 0,
    recipient_id uuid not null references sys.iam_user(id),
    masked_text text not null,
    state varchar(12) not null default 'READY',
    target_user_id varchar(64),
    agent_id bigint,
    app_key_sha256 char(64),
    external_task_id bigint,
    send_outbox_id uuid,
    poll_outbox_id uuid,
    accepted_at timestamptz,
    next_poll_at timestamptz,
    error varchar(100),
    constraint ck_ntf_dingtalk_task_state check (
        state in ('READY', 'REQUESTING', 'ACCEPTED', 'SUCCEEDED', 'FAILED', 'UNKNOWN')
    )
);

create index ix_ntf_dingtalk_task_poll on sys.ntf_dingtalk_task (state, next_poll_at);
alter table sys.ntf_delivery add column dingtalk_task_id uuid references sys.ntf_dingtalk_task(id);
create index ix_ntf_delivery_dingtalk_task on sys.ntf_delivery (dingtalk_task_id);
