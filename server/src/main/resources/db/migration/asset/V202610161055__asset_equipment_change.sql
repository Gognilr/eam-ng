-- WP-2.4/Q-564：B01第4/9节申请原事实；状态流转和设备效果由后续服务拥有。
create table asset.equipment_change (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    doc_no varchar(40) not null,
    status varchar(20) not null default 'DRAFT',
    change_type varchar(12) not null,
    equipment_id uuid not null,
    equipment_code varchar(12) not null,
    equipment_name varchar(100) not null,
    from_location_id uuid,
    to_location_id uuid,
    from_owner_org_id uuid,
    to_owner_org_id uuid,
    owner_org_id uuid not null,
    specialty_code varchar(32) not null,
    domain_code varchar(32) not null,
    status_before varchar(16),
    status_after varchar(16),
    reason text not null,
    planned_at date,
    executed_at timestamptz,
    applicant_id uuid not null,
    applicant_name varchar(50) not null,
    applicant_org_id uuid not null,
    rule_versions jsonb,
    source_doc_type varchar(40),
    source_doc_id uuid,
    constraint fk_equipment_change_equipment foreign key(equipment_id)
        references asset.equipment(id) on delete restrict,
    constraint fk_equipment_change_from_location foreign key(from_location_id)
        references asset.location(id) on delete restrict,
    constraint fk_equipment_change_to_location foreign key(to_location_id)
        references asset.location(id) on delete restrict,
    constraint ck_equipment_change_status check (
        status in ('DRAFT','PENDING_APPROVAL','APPROVED','DONE','REJECTED','CANCELLED')
    ),
    constraint ck_equipment_change_type check (
        change_type in ('TRANSFER','REMOVE','INSTALL','SEAL','UNSEAL','SCRAP')
    )
);
create unique index ux_equipment_change_doc_no on asset.equipment_change(doc_no);
create index ix_equipment_change_equipment_id on asset.equipment_change(equipment_id);
create index ix_equipment_change_status_created_at on asset.equipment_change(status,created_at desc);
create index ix_equipment_change_owner_org_status on asset.equipment_change(owner_org_id,status);
revoke all on asset.equipment_change from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname = 'eam_app') then
        revoke all on asset.equipment_change from eam_app;
        grant select, insert, update on asset.equipment_change to eam_app;
    end if;
end;
$$;
