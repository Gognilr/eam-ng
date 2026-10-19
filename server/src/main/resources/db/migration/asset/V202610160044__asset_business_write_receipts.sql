-- WP-2.3/Q-546/Q-548：业务回写动作实例幂等登记，仅追加，同设备父锁内协调。
create table asset.business_write_receipt (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    source_doc_type varchar(40) not null,
    source_doc_id uuid not null,
    action_instance_id uuid not null,
    equipment_id uuid not null references asset.equipment(id) on delete restrict,
    write_kind varchar(16) not null,
    payload jsonb not null,
    result jsonb not null,
    constraint ux_business_write_receipt unique
        (source_doc_type, source_doc_id, action_instance_id, equipment_id, write_kind),
    constraint ck_business_write_kind check (write_kind in ('USE_STATUS','TECH_STATUS','EVENT')),
    constraint ck_business_write_payload check (jsonb_typeof(payload) = 'object'),
    constraint ck_business_write_result check (jsonb_typeof(result) = 'object')
);
create index ix_business_write_receipt_equipment on asset.business_write_receipt(equipment_id);
revoke all on asset.business_write_receipt from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname = 'eam_app') then
        revoke all on asset.business_write_receipt from eam_app;
        grant select, insert on asset.business_write_receipt to eam_app;
    end if;
end;
$$;
