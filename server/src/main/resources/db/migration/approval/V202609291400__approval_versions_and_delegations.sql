-- WP-1.9：保留不可变的已发布流程版本，并记录委托与抄送。
alter table wf.apv_flow
    add column current_version_id uuid;

create table wf.apv_flow_version (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    flow_id uuid not null references wf.apv_flow(id),
    version_no integer not null,
    status varchar(16) not null default 'DRAFT',
    definition jsonb not null,
    engine_def_id varchar(64),
    engine_def_version integer,
    published_at timestamptz,
    published_by uuid,
    change_note varchar(500),
    constraint ck_apv_flow_version_status
        check (status in ('DRAFT', 'PUBLISHED', 'RETIRED')),
    constraint ux_apv_flow_version_no unique (flow_id, version_no)
);

alter table wf.apv_flow
    add constraint fk_apv_flow_current_version
    foreign key (current_version_id) references wf.apv_flow_version(id);

create index ix_apv_flow_version_status
    on wf.apv_flow_version (flow_id, status, version_no desc);

create unique index ux_apv_flow_one_draft
    on wf.apv_flow_version (flow_id)
    where status = 'DRAFT';

alter table wf.apv_instance
    add column flow_version_id uuid references wf.apv_flow_version(id);

create table wf.apv_delegation (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    from_user_id uuid not null,
    to_user_id uuid not null,
    doc_types varchar(40)[],
    start_at timestamptz not null,
    end_at timestamptz not null,
    reason varchar(200),
    status varchar(16) not null default 'ACTIVE',
    revoked_at timestamptz,
    revoked_by uuid,
    constraint ck_apv_delegation_users check (from_user_id <> to_user_id),
    constraint ck_apv_delegation_period check (start_at < end_at),
    constraint ck_apv_delegation_status check (status in ('ACTIVE', 'CANCELLED', 'EXPIRED'))
);

create index ix_apv_delegation_source
    on wf.apv_delegation (from_user_id, status, start_at, end_at);

create index ix_apv_delegation_target
    on wf.apv_delegation (to_user_id, status, start_at, end_at);

create table wf.apv_cc (
    id uuid primary key default uuidv7(),
    instance_id uuid not null references wf.apv_instance(id),
    user_id uuid not null,
    created_at timestamptz not null,
    read_at timestamptz
);

create index ix_apv_cc_user_read on wf.apv_cc (user_id, read_at);
