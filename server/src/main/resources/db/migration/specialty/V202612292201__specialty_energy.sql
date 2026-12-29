-- 由厂内核准资料维护，应用不可登记、改写或自授。有效期为左闭右开。
create table specialty.site_proof (
    id uuid primary key default uuidv7(), source_ref text not null check(btrim(source_ref)<>''),
    equipment_id uuid not null, location_id uuid not null, subject uuid not null,
    kind text not null, valid_from timestamptz not null, valid_until timestamptz not null,
    withdrawn_at timestamptz, evidence jsonb not null, check(valid_from<valid_until),
    check(jsonb_typeof(evidence)='object')
);
create index ix_site_proof on specialty.site_proof(equipment_id,location_id,subject,kind);
revoke all on specialty.site_proof from public,eam_app;
grant select on specialty.site_proof to eam_app;
create table specialty.energy (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    owner_org_id uuid not null, specialty_code text not null, domain_code text not null,
    location_id uuid not null, equipment_id uuid not null, order_id uuid not null,
    doc_no text not null unique, status text not null, deadline timestamptz not null,
    payload jsonb not null,
    circuit text not null, point text not null, origin uuid, kind text not null,
    removed_at timestamptz, restored_at timestamptz, notified_at timestamptz
);
revoke all on specialty.energy from public, eam_app;
grant select, insert, update on specialty.energy to eam_app;
create index ix_energy_order on specialty.energy(order_id,status);
create index ix_energy_due on specialty.energy(status,deadline);
create table specialty.energy_entry (
    id uuid primary key default uuidv7(),operation uuid not null unique,
    doc_id uuid not null references specialty.energy(id), version integer not null,
    actor uuid, device uuid, action text not null, request jsonb not null,
    snapshot jsonb not null,signature_id uuid unique, recorded_at timestamptz not null,
    unique(doc_id,version)
);
revoke all on specialty.energy_entry from public,eam_app;
grant select,insert on specialty.energy_entry to eam_app;
create index ix_energy_point on specialty.energy(circuit,point,status);
