create schema if not exists contractor;
revoke all on schema contractor from public;
grant usage on schema contractor to eam_app;
alter table contractor.company add column credit_code varchar(18) unique, add column contact_cipher text,
    add column tags text, add column admitted_until date, add column suspended boolean not null default false;
grant insert,update on contractor.company to eam_app;
create table contractor.company_admission (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    company_id uuid not null references contractor.company(id), company_version integer not null,
    instance_id uuid unique, rule_id uuid, completion_id uuid unique, status text not null, original jsonb not null,
    valid_months integer not null, valid_to date);
create unique index ux_ctr_review on contractor.company_admission(company_id) where status='REVIEWING';
create table contractor.evaluation (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    company_id uuid not null references contractor.company(id), safety int not null, quality int not null,
    progress int not null, note text not null);
create table contractor.consent (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    company_id uuid not null references contractor.company(id), notice_id uuid not null, notice text not null,
    ink bytea not null, device_id uuid not null, used_at timestamptz);
create table contractor.ext_person (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    company_id uuid not null references contractor.company(id), name varchar(50) not null,
    identity_hash char(64) not null unique, identity_cipher text not null, identity_mask text not null,
    phone_cipher text, consent_id uuid unique references contractor.consent(id), face bytea, cleared_on date, last_entry date,
    generation integer not null default 0, suspended boolean not null default false, unique(id,company_id));
create table contractor.credential (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    company_id uuid not null references contractor.company(id), person_id uuid,
    kind text not null, type_code text not null, number_cipher text not null, issuer text not null,
    valid_from date not null, valid_to date not null, critical boolean not null, file_id uuid,
    foreign key(person_id,company_id) references contractor.ext_person(id,company_id),
    check(valid_to>=valid_from), check((person_id is null)=(kind='COMPANY')));
create index ix_ctr_credentials on contractor.credential(company_id,person_id,kind,type_code,valid_to);
create table contractor.blacklist (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    company_id uuid not null references contractor.company(id), person_id uuid, reason text not null,
    source text not null, until_on date, lifted_at timestamptz, lift_reason text,
    foreign key(person_id,company_id) references contractor.ext_person(id,company_id));
create unique index ux_ctr_black on contractor.blacklist(company_id,person_id) nulls not distinct where lifted_at is null;
create table contractor.violation (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    company_id uuid not null, person_id uuid not null, source_id uuid unique not null,
    points integer not null check(points>0), period integer not null, rule_id uuid,
    foreign key(person_id,company_id) references contractor.ext_person(id,company_id));
create table contractor.exam_scheme (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    code varchar(40) unique not null, name varchar(100) not null, course_id uuid not null, entry_type text not null,
    level text not null, rules jsonb not null, pass_score int not null check(pass_score between 0 and 100),
    max_retries int not null check(max_retries>=0), valid_months int not null check(valid_months>0), enabled boolean not null default true);
create table contractor.training_record (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    company_id uuid not null, person_id uuid not null, generation integer not null, scheme_id uuid not null references contractor.exam_scheme(id),
    attempt_no int not null, device_id uuid not null, photo bytea, paper_id uuid unique,
    finished_at timestamptz, answers jsonb, score int, passed boolean, valid_to date, request_id uuid not null unique,
    foreign key(person_id,company_id) references contractor.ext_person(id,company_id),
    unique(person_id,scheme_id,generation,attempt_no));
create unique index ux_ctr_exam_open on contractor.training_record(person_id,scheme_id,generation) where finished_at is null;
create table contractor.reminder (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    credential_id uuid not null references contractor.credential(id), due date not null, unique(credential_id,due));
insert into sys.cfg_param(code,module_code,name,value_type,default_value,description) values
('contractor.admission-months','contractor','单位准入有效月数','INTEGER','12','B07 第 3 节'),
('contractor.face-retention-months','contractor','清退后人脸保留月数','INTEGER','12','B07 第 3 节'),
('contractor.blacklist-months','contractor','记分黑名单月数','INTEGER','12','B07 第 3 节') on conflict(code) do nothing;
revoke all on contractor.company_admission from public, eam_app;
grant select, insert, update on contractor.company_admission to eam_app;
revoke all on contractor.evaluation from public, eam_app;
grant select, insert, update on contractor.evaluation to eam_app;
revoke all on contractor.consent from public, eam_app;
grant select, insert, update on contractor.consent to eam_app;
revoke all on contractor.ext_person from public, eam_app;
grant select, insert, update on contractor.ext_person to eam_app;
revoke all on contractor.credential from public, eam_app;
grant select, insert, update on contractor.credential to eam_app;
revoke all on contractor.blacklist from public, eam_app;
grant select, insert, update on contractor.blacklist to eam_app;
revoke all on contractor.violation from public, eam_app;
grant select, insert, update on contractor.violation to eam_app;
revoke all on contractor.exam_scheme from public, eam_app;
grant select, insert, update on contractor.exam_scheme to eam_app;
revoke all on contractor.training_record from public, eam_app;
grant select, insert, update on contractor.training_record to eam_app;
revoke all on contractor.reminder from public, eam_app;
grant select, insert, update on contractor.reminder to eam_app;
