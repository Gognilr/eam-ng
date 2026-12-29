create schema if not exists moc;
revoke all on schema moc from public;
grant usage on schema moc to eam_app;

create table moc.moc (
    id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid,
    updated_at timestamptz not null,updated_by uuid,version integer not null default 0,
    doc_no varchar(50) not null unique,owner_org_id uuid not null,specialty_code varchar(48),domain_code varchar(48),
    source_type varchar(32),source_id uuid,source_version int,equipment_id uuid,location_id uuid,
    status varchar(40) not null,payload jsonb not null,approval_id uuid, unique(source_type,source_id,source_version)
);
create index ix_moc_scope on moc.moc(owner_org_id,status);
create table moc.revision (
    id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid,device_id uuid,
    doc_id uuid not null references moc.moc(id),version int not null,action varchar(50) not null,
    op_id uuid not null unique,request jsonb not null,snapshot jsonb not null,unique(doc_id,version)
);
grant select,insert,update on moc.moc to eam_app;
grant select,insert on moc.revision to eam_app;
create table moc.template (
    id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid,
    updated_at timestamptz not null,updated_by uuid,version integer not null default 0,code varchar(64) unique not null,items jsonb not null
);
grant select,insert,update on moc.template to eam_app;
