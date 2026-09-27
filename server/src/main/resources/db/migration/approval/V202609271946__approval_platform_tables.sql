-- WP-1.0：审批流、实例、待办和动作记录（P2）。
create table wf.apv_flow (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    flow_code varchar(64) not null unique,
    name varchar(100) not null,
    doc_type varchar(40) not null,
    gate_code varchar(32) not null,
    engine_def_id varchar(64),
    engine_def_version integer,
    description varchar(300),
    enabled boolean not null default true
);

create table wf.apv_instance (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    doc_type varchar(40) not null,
    doc_id uuid not null,
    doc_no varchar(40),
    doc_title varchar(200),
    gate_code varchar(32) not null,
    flow_code varchar(64) not null,
    engine_instance_id varchar(64) not null,
    engine_def_version integer not null,
    status varchar(16) not null default 'RUNNING',
    applicant_user_id uuid not null,
    facts jsonb,
    started_at timestamptz not null,
    ended_at timestamptz
);

create index ix_apv_instance_doc on wf.apv_instance (doc_type, doc_id);
create index ix_apv_instance_applicant on wf.apv_instance (applicant_user_id, status);

create table wf.apv_task (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    instance_id uuid not null references wf.apv_instance(id),
    engine_task_id varchar(64) not null,
    node_code varchar(64) not null,
    node_name varchar(100) not null,
    assignee_user_id uuid not null,
    delegated_from_user_id uuid,
    status varchar(16) not null default 'PENDING',
    due_at timestamptz,
    done_at timestamptz,
    action varchar(16),
    opinion text,
    signature_id uuid
);

create index ix_apv_task_todo
    on wf.apv_task (assignee_user_id, status, created_at desc);
create index ix_apv_task_instance on wf.apv_task (instance_id);

create table wf.apv_action_log (
    id uuid primary key default uuidv7(),
    instance_id uuid not null references wf.apv_instance(id),
    task_id uuid,
    node_code varchar(64),
    action varchar(20) not null,
    operator_id uuid,
    operator_name varchar(50),
    target_user_ids uuid[],
    target_node_code varchar(64),
    opinion text,
    signature_id uuid,
    device_id uuid,
    occurred_at timestamptz not null
);

create index ix_apv_action_instance
    on wf.apv_action_log (instance_id, occurred_at);
