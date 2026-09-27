-- WP-1.0：通用状态日志和单据类型登记（P2）。
create table sys.lc_state_log (
    id uuid primary key default uuidv7(),
    doc_type varchar(40) not null,
    doc_id uuid not null,
    from_state varchar(32),
    to_state varchar(32) not null,
    event varchar(32) not null,
    skipped boolean not null default false,
    auto boolean not null default false,
    comment text,
    operator_id uuid,
    operator_name varchar(50),
    device_id uuid,
    rule_refs jsonb,
    occurred_at timestamptz not null
);

create index ix_lc_state_log_doc
    on sys.lc_state_log (doc_type, doc_id, occurred_at);

create table sys.lc_doc_type (
    code varchar(40) primary key,
    module_code varchar(32) not null,
    name varchar(50) not null,
    table_name varchar(100) not null,
    scope_org_fields varchar(64)[],
    specialty_field varchar(64),
    domain_field varchar(64),
    number_rule_code varchar(64),
    ext_template_code varchar(64),
    route_template varchar(200),
    deprecated boolean not null default false
);
