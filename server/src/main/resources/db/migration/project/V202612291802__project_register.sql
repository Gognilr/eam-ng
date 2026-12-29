create schema if not exists project;
revoke all on schema project from public;
grant usage on schema project to eam_app;

create table project.project (
    id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid,
    updated_at timestamptz not null,updated_by uuid,version integer not null default 0,
    doc_no varchar(50) not null unique,owner_org_id uuid not null,specialty_code varchar(48),domain_code varchar(48),
    source_type varchar(32),source_id uuid,source_version int,equipment_id uuid,location_id uuid,
    status varchar(40) not null,payload jsonb not null,approval_id uuid, unique(source_type,source_id,source_version)
);
create index ix_project_scope on project.project(owner_org_id,status);
create table project.revision (
    id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid,device_id uuid,
    doc_id uuid not null references project.project(id),version int not null,action varchar(50) not null,
    op_id uuid not null unique,request jsonb not null,snapshot jsonb not null,unique(doc_id,version)
);
grant select,insert,update on project.project to eam_app;
grant select,insert on project.revision to eam_app;
create table project.project_type (
    id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid,
    updated_at timestamptz not null,updated_by uuid,version integer not null default 0,code varchar(40) unique not null,settings jsonb not null
);
create table project.assignment (
    id uuid primary key default uuidv7(),project_id uuid not null references project.project(id),
    equipment_id uuid not null,subitem_id uuid not null,backlog_id uuid unique,order_id uuid unique,
    completed_at timestamptz,completion_id uuid unique,created_by uuid not null,created_at timestamptz not null,
    unique(project_id,subitem_id),check ((completed_at is null)=(completion_id is null))
);
create table project.change_order (
    id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid,
    updated_at timestamptz not null,updated_by uuid,version integer not null default 0,project_id uuid not null references project.project(id),doc_no varchar(50) unique not null,
    owner_org_id uuid not null,specialty_code varchar(48),domain_code varchar(48),status varchar(30) not null,
    approval_id uuid unique,payload jsonb not null
);
create table project.field_signature (
    id uuid primary key,project_id uuid not null references project.project(id),target_id uuid not null,
    person_id uuid not null,created_by uuid not null,created_at timestamptz not null,content jsonb not null,
    unique(project_id,target_id,person_id)
);
grant select,insert,update on project.project_type,project.assignment,project.change_order to eam_app;
grant select,insert on project.field_signature to eam_app;

create table project.delivery (
    id uuid primary key default uuidv7(),project_id uuid not null,subitem_id uuid not null,
    order_id uuid not null unique,completion_id uuid not null unique,completed_at timestamptz not null,
    source_type varchar(32) not null,source_id uuid not null,source_version int not null,created_at timestamptz not null,
    unique(project_id,subitem_id),foreign key(project_id,subitem_id) references project.assignment(project_id,subitem_id)
);
grant select,insert on project.delivery to eam_app;
