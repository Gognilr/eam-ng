create schema if not exists knowledge;
revoke all on schema knowledge from public;
grant usage on schema knowledge to eam_app;
create table knowledge.doc_category (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    code varchar(40) unique not null, name varchar(100) not null, parent_code varchar(40) references knowledge.doc_category(code));
insert into knowledge.doc_category(code,name) values ('POLICY','管理制度'),('STANDARD','技术标准'),('MANUAL','设备说明书'),
 ('PROCEDURE','操作规程'),('COURSE','培训课件'),('PLAN','应急预案'),('OTHER','其他'),('SYS_HELP','系统操作指南');
create table knowledge.regulation (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    number varchar(80) not null unique, title varchar(200) not null, issuer varchar(200) not null,
    kind text not null, specialty text, effective date not null, replacement uuid references knowledge.regulation(id),
    file_id uuid, status text not null default 'CURRENT', check (replacement is distinct from id));
create table knowledge.document_version (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    number varchar(60) not null, revision integer not null, category varchar(40) not null references knowledge.doc_category(code),
    owner_org_id uuid not null, title varchar(200) not null, body text not null, extracted text not null default '',
    effective date not null, review_days integer, review_due date, status text not null default 'DRAFT',
    change_note text not null, audience jsonb not null, file_id uuid, poster_id uuid, mime text, equipment_id uuid, class_id uuid,
    regulation_id uuid references knowledge.regulation(id), unique(number,revision));
create unique index ux_kb_pending on knowledge.document_version(number) where status in ('DRAFT','PENDING_APPROVAL','ABOLISH_PENDING','SCHEDULED');
create unique index ux_kb_effective on knowledge.document_version(number) where status in ('PUBLISHED','ABOLISH_PENDING');
create table knowledge.review (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    document_id uuid not null references knowledge.document_version(id), action text not null, instance_id uuid unique not null,
    submitted_version integer not null, rule_id uuid not null, completion_id uuid unique, result text);
create table knowledge.campaign (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    source_type varchar(40) not null, source_id uuid not null, audience jsonb not null, due date not null, mandatory boolean not null);
create table knowledge.reader (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    campaign_id uuid not null references knowledge.campaign(id), user_id uuid not null, org_id uuid,
    opened_at timestamptz, confirmed_at timestamptz, reminded_at timestamptz, escalated_at timestamptz, unique(campaign_id,user_id));
create index ix_kb_reader_user on knowledge.reader(user_id,campaign_id);
create table knowledge.help_topic (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    page varchar(120) not null, document_id uuid not null references knowledge.document_version(id),
    role_id uuid, enabled boolean not null default true, unique nulls not distinct(page,document_id,role_id));
create table knowledge.release_note_read (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    user_id uuid not null, document_id uuid not null references knowledge.document_version(id),
    unique(user_id,document_id));
create table knowledge.question (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    category varchar(40) not null, kind text not null, stem text not null, choices jsonb not null,
    answer jsonb not null, explanation text not null, enabled boolean not null default true);
create table knowledge.paper (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    questions jsonb not null);
create table knowledge.internal_training (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    course_id uuid not null references knowledge.document_version(id), person_id uuid not null,
    held_at timestamptz not null, score integer check(score between 0 and 100), unique(course_id,person_id,held_at));
create table knowledge.reminder (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp,
    created_by uuid, updated_at timestamptz not null default current_timestamp, updated_by uuid,
    version integer not null default 0,
    topic text not null, subject uuid not null, due date not null, unique(topic,subject,due));
insert into sys.file_category_rule(category,volume_code,path_pattern,max_size_mb,allowed_types,thumbnail,encrypt)
select 'KB_SOURCE','LOCAL','{yyyy}/{MM}/{blobId}.{ext}',30,array['application/pdf','application/msword','application/vnd.openxmlformats-officedocument.wordprocessingml.document','video/mp4'],false,true where exists(select 1 from sys.file_volume where code='LOCAL') on conflict(category) do nothing;
revoke all on knowledge.doc_category from public, eam_app;
grant select, insert, update on knowledge.doc_category to eam_app;
revoke all on knowledge.regulation from public, eam_app;
grant select, insert, update on knowledge.regulation to eam_app;
revoke all on knowledge.document_version from public, eam_app;
grant select, insert, update on knowledge.document_version to eam_app;
revoke all on knowledge.review from public, eam_app;
grant select, insert, update on knowledge.review to eam_app;
revoke all on knowledge.campaign from public, eam_app;
grant select, insert, update on knowledge.campaign to eam_app;
revoke all on knowledge.reader from public, eam_app;
grant select, insert, update on knowledge.reader to eam_app;
revoke all on knowledge.help_topic from public, eam_app;
grant select, insert, update on knowledge.help_topic to eam_app;
revoke all on knowledge.release_note_read from public, eam_app;
grant select, insert, update on knowledge.release_note_read to eam_app;
revoke all on knowledge.question from public, eam_app;
grant select, insert, update on knowledge.question to eam_app;
revoke all on knowledge.paper from public, eam_app;
grant select, insert, update on knowledge.paper to eam_app;
revoke all on knowledge.internal_training from public, eam_app;
grant select, insert, update on knowledge.internal_training to eam_app;
revoke all on knowledge.reminder from public, eam_app;
grant select, insert, update on knowledge.reminder to eam_app;
