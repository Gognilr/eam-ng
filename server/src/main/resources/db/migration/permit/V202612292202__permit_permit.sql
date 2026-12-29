create schema if not exists permit;
revoke all on schema permit from public;
grant usage on schema permit to eam_app;
create table permit.counter(owner_org_id uuid not null,year_no integer not null,
    seq int not null check(seq between 1 and 9999),primary key(owner_org_id,year_no));
revoke all on permit.counter from public,eam_app;
grant select,insert,update on permit.counter to eam_app;
create table permit.permit (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    owner_org_id uuid not null, specialty_code text not null, domain_code text not null,
    location_id uuid not null, equipment_id uuid not null, order_id uuid not null,
    doc_no text not null unique, status text not null, deadline timestamptz not null,
    payload jsonb not null,
    frozen boolean not null default false, mode text not null, blind_key text
);
revoke all on permit.permit from public, eam_app;
grant select, insert, update on permit.permit to eam_app;
create index ix_permit_order on permit.permit(order_id,status);
create index ix_permit_due on permit.permit(status,deadline);
create table permit.entry (
    id uuid primary key default uuidv7(),operation uuid not null unique,
    doc_id uuid not null references permit.permit(id), version integer not null,
    actor uuid, device uuid, action text not null, request jsonb not null,
    snapshot jsonb not null,signature_id uuid unique, recorded_at timestamptz not null,
    unique(doc_id,version)
);
revoke all on permit.entry from public,eam_app;
grant select,insert on permit.entry to eam_app;
create unique index ux_permit_blind on permit.permit(blind_key) where status not in ('CANCELLED','CLOSED','RETURNED');
