-- WP-1.5：字典、编码规则、功能开关、表单配置与配置包日志（P3 1.1–1.6）。
create table sys.cfg_dict_type (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    code varchar(40) not null unique,
    name varchar(50) not null,
    module_code varchar(32) not null,
    hierarchical boolean not null default false,
    items_editable boolean not null default true,
    description varchar(300)
);

create table sys.cfg_dict_item (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    sync_seq bigint not null default nextval('sys.sync_seq'),
    type_code varchar(40) not null references sys.cfg_dict_type(code) on delete restrict,
    code varchar(64) not null,
    name varchar(100) not null,
    parent_code varchar(64),
    sort integer not null default 0,
    color varchar(16),
    extra jsonb,
    builtin boolean not null default false,
    enabled boolean not null default true,
    remark varchar(200),
    constraint ux_cfg_dict_item_type_code unique (type_code, code),
    constraint fk_cfg_dict_item_parent foreign key (type_code, parent_code)
        references sys.cfg_dict_item(type_code, code) on delete restrict
);

create index ix_cfg_dict_item_parent on sys.cfg_dict_item (type_code, parent_code);
create index ix_cfg_dict_item_sync on sys.cfg_dict_item (sync_seq);
create trigger tr_cfg_dict_item_touch_sync_seq
    before insert or update on sys.cfg_dict_item
    for each row execute function sys.touch_sync_seq();

create table sys.cfg_number_rule (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    code varchar(64) not null unique,
    name varchar(100) not null,
    segments jsonb not null,
    sample varchar(60),
    enabled boolean not null default true
);

create table sys.cfg_number_seq (
    rule_code varchar(64) not null references sys.cfg_number_rule(code) on delete restrict,
    scope_key varchar(100) not null,
    current_value bigint not null,
    updated_at timestamptz not null default now(),
    primary key (rule_code, scope_key)
);

create table sys.cfg_feature_flag (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    code varchar(100) not null unique,
    module_code varchar(32) not null,
    name varchar(100) not null,
    enabled boolean not null default false,
    description varchar(500) not null
);

create table sys.cfg_form_field (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    sync_seq bigint not null default nextval('sys.sync_seq'),
    form_code varchar(64) not null,
    field_key varchar(64) not null,
    label varchar(50),
    visible_web boolean not null default true,
    visible_mobile boolean not null default false,
    required_web boolean not null default false,
    required_mobile boolean not null default false,
    default_source varchar(32),
    help_text varchar(200),
    sort integer not null default 0,
    constraint ux_cfg_form_field_form_key unique (form_code, field_key)
);

create index ix_cfg_form_field_sync on sys.cfg_form_field (sync_seq);
create trigger tr_cfg_form_field_touch_sync_seq
    before insert or update on sys.cfg_form_field
    for each row execute function sys.touch_sync_seq();

create table sys.cfg_package_log (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    direction varchar(8) not null,
    package_name varchar(200) not null,
    source_env varchar(50),
    system_version varchar(20) not null,
    file_id uuid references sys.file_object(id) on delete restrict,
    summary jsonb not null,
    diff jsonb,
    applied_items jsonb,
    status varchar(16) not null,
    constraint ck_cfg_package_direction check (direction in ('EXPORT', 'IMPORT')),
    constraint ck_cfg_package_status check (status in ('EXPORTED', 'PREVIEWED', 'APPLIED', 'FAILED'))
);

create index ix_cfg_package_log_created on sys.cfg_package_log (created_at desc);
