create table specialty.professional (
    id uuid primary key default uuidv7(), created_at timestamptz not null, created_by uuid not null,
    updated_at timestamptz not null, updated_by uuid, version integer not null default 0,
    owner_org_id uuid not null, specialty_code text not null, domain_code text not null,
    location_id uuid not null, unit_id uuid, equipment_id uuid not null, installation_id uuid not null,
    kind text not null, code text not null, status text not null, due_date date,
    payload jsonb not null, unique(equipment_id,installation_id,kind,code)
);
create index ix_professional_scope on specialty.professional(owner_org_id,specialty_code,domain_code,due_date);
create unique index uq_professional_interlock on specialty.professional(unit_id,code) where kind='INTERLOCK';
create unique index uq_professional_relay on specialty.professional(equipment_id,installation_id) where kind='RELAY';
create table specialty.professional_entry (
    id uuid primary key default uuidv7(), doc_id uuid not null references specialty.professional(id),
    version integer not null, created_at timestamptz not null, created_by uuid, device_id uuid,
    action text not null, op_id uuid not null unique, input jsonb not null, snapshot jsonb not null,
    unique(doc_id,version)
);
create table specialty.professional_notice (
    doc_id uuid not null references specialty.professional(id), day date not null,
    topic text not null, primary key(doc_id,day,topic)
);
revoke all on specialty.professional,specialty.professional_entry,specialty.professional_notice from public;
grant select,insert,update on specialty.professional to eam_app;
grant select,insert on specialty.professional_entry,specialty.professional_notice to eam_app;
revoke update,delete on specialty.professional_entry,specialty.professional_notice from eam_app;

create table specialty.setpoint_request (
    circuit uuid not null references specialty.professional(id), origin_version integer not null,
    created_at timestamptz not null, created_by uuid not null, old_value text not null,
    proposed text not null, reason text not null, primary key(circuit,origin_version)
);
grant select,insert on specialty.setpoint_request to eam_app;
revoke update,delete on specialty.setpoint_request from eam_app;
