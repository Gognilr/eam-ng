-- WP-1.0：组织与人员最小骨架表（P1）。
create table sys.org_type (
    code varchar(32) primary key,
    name varchar(50) not null,
    description varchar(200),
    sort integer not null default 0,
    enabled boolean not null default true
);

create table sys.org_unit (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    sync_seq bigint,
    parent_id uuid references sys.org_unit(id),
    path varchar(1000) not null,
    depth integer not null,
    code varchar(32) not null unique,
    name varchar(100) not null,
    short_name varchar(50),
    type_code varchar(32) not null references sys.org_type(code),
    supervisor_post_id uuid,
    sort integer not null default 0,
    status varchar(16) not null default 'ACTIVE',
    remark varchar(200)
);

create index ix_org_unit_parent_id on sys.org_unit (parent_id);
create index ix_org_unit_path on sys.org_unit (path text_pattern_ops);
create unique index ux_org_unit_parent_name_active
    on sys.org_unit (parent_id, name) where status = 'ACTIVE';

create table sys.org_person (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    sync_seq bigint,
    emp_no varchar(32) not null unique,
    name varchar(50) not null,
    person_type varchar(20) not null default 'EMPLOYEE',
    org_unit_id uuid not null references sys.org_unit(id),
    specialty_codes varchar(32)[],
    mobile_enc varchar(200),
    mobile_hash varchar(64),
    photo_file_id uuid,
    signature_sample_file_id uuid,
    status varchar(16) not null default 'ACTIVE',
    left_date date,
    remark varchar(200)
);

create index ix_org_person_org_unit on sys.org_person (org_unit_id);

create table sys.org_post (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    code varchar(32) not null unique,
    name varchar(100) not null,
    org_unit_id uuid not null references sys.org_unit(id),
    duty_code varchar(32),
    description varchar(500),
    sort integer not null default 0,
    enabled boolean not null default true
);

create index ix_org_post_org_unit on sys.org_post (org_unit_id);
alter table sys.org_unit
    add constraint fk_org_unit_supervisor_post
    foreign key (supervisor_post_id) references sys.org_post(id);

create table sys.org_person_post (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    person_id uuid not null references sys.org_person(id),
    post_id uuid not null references sys.org_post(id),
    primary_post boolean not null default true,
    start_date date not null,
    end_date date
);

create index ix_org_person_post_person on sys.org_person_post (person_id);
create index ix_org_person_post_post on sys.org_person_post (post_id);
