-- WP-1.0：规则集、版本、规则行与求值留痕（P2）。
create table sys.rule_set (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    type_code varchar(64) not null unique,
    name varchar(100) not null,
    description varchar(500),
    current_version_id uuid
);

create table sys.rule_set_version (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    rule_set_id uuid not null references sys.rule_set(id),
    version_no integer not null,
    status varchar(16) not null default 'DRAFT',
    hit_policy varchar(10) not null,
    effective_from timestamptz,
    published_at timestamptz,
    published_by uuid,
    change_note varchar(500),
    constraint ux_rule_set_version unique (rule_set_id, version_no)
);

alter table sys.rule_set
    add constraint fk_rule_set_current_version
    foreign key (current_version_id) references sys.rule_set_version(id);

create table sys.rule_row (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    version_id uuid not null references sys.rule_set_version(id),
    seq integer not null,
    name varchar(100),
    condition jsonb not null,
    outputs jsonb not null,
    enabled boolean not null default true,
    remark varchar(300),
    constraint ux_rule_row_seq unique (version_id, seq)
);

create table sys.rule_decision_log (
    id uuid primary key default uuidv7(),
    doc_type varchar(40) not null,
    doc_id uuid not null,
    rule_type_code varchar(64) not null,
    version_id uuid not null references sys.rule_set_version(id),
    matched_row_ids uuid[] not null,
    outputs jsonb not null,
    facts_digest jsonb not null,
    evaluated_at timestamptz not null
);

create index ix_rule_decision_doc
    on sys.rule_decision_log (doc_type, doc_id, evaluated_at);
