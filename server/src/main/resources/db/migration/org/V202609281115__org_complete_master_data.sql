-- WP-1.3：补齐组织、人员、任职和资格授权主数据（P1 第 4 节）。
create extension if not exists pg_trgm;

alter table sys.org_unit drop constraint org_unit_type_code_fkey;
alter table sys.org_type drop constraint org_type_pkey;
alter table sys.org_type add column id uuid default uuidv7();
alter table sys.org_type add column created_at timestamptz not null default now();
alter table sys.org_type add column created_by uuid;
alter table sys.org_type add column updated_at timestamptz;
alter table sys.org_type add column updated_by uuid;
alter table sys.org_type add column version integer not null default 0;
alter table sys.org_type alter column id set not null;
alter table sys.org_type add constraint pk_org_type primary key (id);
alter table sys.org_type add constraint ux_org_type_code unique (code);
alter table sys.org_unit
    add constraint fk_org_unit_type_code foreign key (type_code) references sys.org_type(code);

create table sys.org_tag (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    code varchar(32) not null unique,
    name varchar(50) not null,
    description varchar(200),
    unique_organization boolean not null default false,
    enabled boolean not null default true
);

create table sys.org_unit_tag (
    unit_id uuid not null references sys.org_unit(id),
    tag_code varchar(32) not null references sys.org_tag(code),
    primary key (unit_id, tag_code)
);

create table sys.org_change_log (
    id uuid primary key default uuidv7(),
    unit_id uuid not null references sys.org_unit(id),
    change_type varchar(16) not null,
    before_value jsonb,
    after_value jsonb,
    reason varchar(200),
    changed_by uuid references sys.iam_user(id),
    changed_at timestamptz not null default now(),
    constraint ck_org_change_log_type
        check (change_type in ('CREATE', 'RENAME', 'MOVE', 'TYPE', 'TAG', 'UPDATE', 'DISABLE', 'ENABLE'))
);

create index ix_org_change_log_unit_changed_at
    on sys.org_change_log (unit_id, changed_at desc);

create table sys.org_duty (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    code varchar(32) not null unique,
    name varchar(50) not null,
    rank integer not null default 0,
    description varchar(200),
    enabled boolean not null default true,
    constraint ck_org_duty_rank_nonnegative check (rank >= 0)
);

create table sys.org_qualification_type (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    code varchar(40) not null unique,
    name varchar(100) not null,
    category varchar(16) not null,
    scope_kind varchar(16) not null default 'NONE',
    default_valid_months integer,
    remind_days integer not null default 30,
    requires_attachment boolean not null default false,
    description varchar(300),
    enabled boolean not null default true,
    constraint ck_org_qualification_type_category
        check (category in ('APPROVAL', 'ROLE', 'CERT')),
    constraint ck_org_qualification_type_scope
        check (scope_kind in ('NONE', 'LOCATION', 'SPECIALTY')),
    constraint ck_org_qualification_type_months
        check (default_valid_months is null or default_valid_months > 0),
    constraint ck_org_qualification_type_remind_days check (remind_days >= 0)
);

create table sys.org_person_qualification (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    person_id uuid not null references sys.org_person(id),
    qual_type_code varchar(40) not null references sys.org_qualification_type(code),
    scope_location_ids uuid[],
    scope_specialty_codes varchar(32)[],
    cert_no varchar(64),
    issuer varchar(100),
    valid_from date not null,
    valid_to date,
    status varchar(16) not null default 'VALID',
    revoked_reason varchar(200),
    constraint ck_org_person_qualification_status
        check (status in ('VALID', 'EXPIRED', 'REVOKED')),
    constraint ck_org_person_qualification_date_range
        check (valid_to is null or valid_to >= valid_from)
);

create index ix_org_person_qualification_person
    on sys.org_person_qualification (person_id);
create index ix_org_person_qualification_type_status_valid_to
    on sys.org_person_qualification (qual_type_code, status, valid_to);

alter table sys.org_person
    add constraint fk_org_person_photo_file
        foreign key (photo_file_id) references sys.file_object(id),
    add constraint fk_org_person_signature_file
        foreign key (signature_sample_file_id) references sys.file_object(id),
    add constraint ck_org_person_type check (person_type in ('EMPLOYEE', 'RESIDENT')),
    add constraint ck_org_person_status check (status in ('ACTIVE', 'LEFT')),
    add constraint ck_org_person_left_date
        check ((status = 'LEFT' and left_date is not null) or status = 'ACTIVE');

create index ix_org_person_name_trgm on sys.org_person using gin (name gin_trgm_ops);

create sequence if not exists sys.sync_seq;

create or replace function sys.touch_sync_seq()
returns trigger
language plpgsql
as $$
begin
    new.sync_seq := nextval('sys.sync_seq');
    return new;
end;
$$;

update sys.org_unit set sync_seq = nextval('sys.sync_seq') where sync_seq is null;
update sys.org_person set sync_seq = nextval('sys.sync_seq') where sync_seq is null;
alter table sys.org_unit alter column sync_seq set not null;
alter table sys.org_person alter column sync_seq set not null;

create trigger tr_org_unit_touch_sync_seq
    before insert or update on sys.org_unit
    for each row execute function sys.touch_sync_seq();
create trigger tr_org_person_touch_sync_seq
    before insert or update on sys.org_person
    for each row execute function sys.touch_sync_seq();
