-- WP-1.0：权限点、角色关联、数据范围与单据参与人（P1）。
create table sys.auth_permission (
    code varchar(100) primary key,
    module_code varchar(32) not null,
    name varchar(100) not null,
    perm_type varchar(10) not null,
    parent_code varchar(100),
    sort integer not null default 0,
    deprecated boolean not null default false,
    synced_at timestamptz not null default now()
);

create table sys.auth_role (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    code varchar(50) not null unique,
    name varchar(100) not null,
    builtin boolean not null default false,
    description varchar(300),
    enabled boolean not null default true
);

create table sys.auth_role_permission (
    role_id uuid not null references sys.auth_role(id),
    permission_code varchar(100) not null references sys.auth_permission(code),
    primary key (role_id, permission_code)
);

create table sys.auth_post_role (
    post_id uuid not null references sys.org_post(id),
    role_id uuid not null references sys.auth_role(id),
    primary key (post_id, role_id)
);

create table sys.auth_user_role (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    user_id uuid not null references sys.iam_user(id),
    role_id uuid not null references sys.auth_role(id),
    valid_from date not null,
    valid_to date,
    reason varchar(200) not null
);

create table sys.auth_scope_rule (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    role_id uuid not null references sys.auth_role(id),
    access varchar(8) not null default 'WRITE',
    doc_types varchar(40)[],
    org_scope varchar(20) not null,
    org_ids uuid[],
    specialty_scope varchar(16) not null default 'ALL',
    specialty_codes varchar(32)[],
    domain_scope varchar(16) not null default 'ALL',
    domain_codes varchar(32)[],
    remark varchar(200)
);

create index ix_auth_scope_rule_role on sys.auth_scope_rule (role_id);

create table sys.auth_doc_participant (
    id uuid primary key default uuidv7(),
    doc_type varchar(40) not null,
    doc_id uuid not null,
    user_id uuid not null references sys.iam_user(id),
    part_role varchar(16) not null,
    created_at timestamptz not null default now(),
    constraint ux_auth_doc_participant unique (doc_type, doc_id, user_id, part_role)
);

create index ix_auth_doc_participant_user
    on sys.auth_doc_participant (user_id, doc_type);

create table sys.auth_version (
    id smallint primary key default 1,
    version bigint not null
);

insert into sys.auth_version (id, version) values (1, 0);
