-- WP-1.6：属性模板、不可变版本、字段索引和迁移任务（P3 第 2 节）。
create table sys.attr_template (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    code varchar(64) not null unique,
    name varchar(100) not null,
    target_kind varchar(20) not null,
    target_ref varchar(64),
    current_version_id uuid,
    description varchar(300),
    enabled boolean not null default true,
    constraint ck_attr_template_target_kind check (
        target_kind in ('EQUIP_CLASS', 'SE_REG', 'DOC_EXT', 'METER_CLASS', 'TICKET_TYPE', 'RECORD_TYPE')
    )
);

create unique index ux_attr_template_target_ref
    on sys.attr_template (target_kind, target_ref)
    where target_ref is not null;
create unique index ux_attr_template_default_target
    on sys.attr_template (target_kind)
    where target_ref is null;

create table sys.attr_template_version (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    template_id uuid not null references sys.attr_template(id) on delete restrict,
    version_no integer not null,
    status varchar(16) not null default 'DRAFT',
    definition jsonb not null,
    change_note varchar(500),
    published_at timestamptz,
    published_by uuid,
    constraint ux_attr_template_version_no unique (template_id, version_no),
    constraint ck_attr_template_version_status check (status in ('DRAFT', 'PUBLISHED', 'RETIRED'))
);

create unique index ux_attr_template_one_draft
    on sys.attr_template_version (template_id)
    where status = 'DRAFT';
alter table sys.attr_template
    add constraint fk_attr_template_current_version
    foreign key (current_version_id) references sys.attr_template_version(id)
    deferrable initially deferred;

create table sys.attr_field_index (
    template_version_id uuid not null references sys.attr_template_version(id) on delete restrict,
    field_path varchar(130) not null,
    label varchar(150) not null,
    data_type varchar(20) not null,
    unit_code varchar(20),
    dict_type varchar(40),
    scope varchar(12) not null,
    searchable boolean not null default false,
    listable boolean not null default false,
    importable boolean not null default false,
    primary key (template_version_id, field_path),
    constraint ck_attr_field_index_scope check (scope in ('FIELD', 'SUBTABLE', 'RECORD'))
);

create table sys.attr_migration (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    template_id uuid not null references sys.attr_template(id) on delete restrict,
    from_version_id uuid not null references sys.attr_template_version(id) on delete restrict,
    to_version_id uuid not null references sys.attr_template_version(id) on delete restrict,
    mapping jsonb not null,
    status varchar(16) not null,
    affected_count integer,
    done_count integer,
    error_summary jsonb,
    constraint ck_attr_migration_status check (status in ('PREVIEWED', 'RUNNING', 'DONE', 'FAILED')),
    constraint ck_attr_migration_counts check (
        (affected_count is null or affected_count >= 0)
        and (done_count is null or done_count >= 0)
    )
);

create index ix_attr_migration_template_created
    on sys.attr_migration (template_id, created_at desc);
