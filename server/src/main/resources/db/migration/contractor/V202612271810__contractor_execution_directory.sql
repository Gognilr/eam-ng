-- B07 §3.1 仅接本地已核名录，不导入人员和授权。
create schema if not exists contractor;
create table contractor.company (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null, created_by uuid not null,
    updated_at timestamptz not null, updated_by uuid not null, version integer not null default 0,
    name varchar(200) not null, owner_org_id uuid not null, specialty_code varchar(32) not null,
    linked_org_id uuid, enabled boolean not null, valid_from timestamptz not null, valid_to timestamptz,
    check(valid_to is null or valid_to>valid_from)
);
create index ix_company_owner on contractor.company(owner_org_id,specialty_code) where enabled;
create unique index ux_company_resident on contractor.company(linked_org_id,owner_org_id,specialty_code)
    where enabled and linked_org_id is not null;
revoke all on schema contractor from public;
grant usage on schema contractor to eam_app;
revoke all on contractor.company from public,eam_app;
grant select on contractor.company to eam_app;
