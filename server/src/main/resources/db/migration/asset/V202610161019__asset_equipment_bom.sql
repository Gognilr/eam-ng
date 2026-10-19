-- WP-2.4/Q-555/Q-556：设备和型号BOM独立归属；历史保留，不自动复制或继承。
create table asset.equipment_bom (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    equipment_id uuid,
    model_id uuid,
    part_code varchar(40),
    part_name varchar(100) not null,
    u8_inv_code varchar(60),
    qty numeric(14,4),
    unit varchar(20),
    key_spare boolean not null default false,
    min_stock_qty numeric(14,4),
    sort integer not null default 0,
    remark varchar(200),
    deleted_at timestamptz,
    deleted_by uuid,
    delete_reason varchar(300),
    constraint fk_equipment_bom_equipment foreign key(equipment_id) references asset.equipment(id) on delete restrict,
    constraint fk_equipment_bom_model foreign key(model_id) references asset.model(id) on delete restrict,
    constraint ck_equipment_bom_owner check ((equipment_id is null) <> (model_id is null)),
    constraint ck_equipment_bom_deletion check (
        (deleted_at is null and deleted_by is null and delete_reason is null)
        or (deleted_at is not null and deleted_by is not null and delete_reason is not null and btrim(delete_reason) <> '')
    )
);
create index ix_equipment_bom_equipment on asset.equipment_bom(equipment_id);
create index ix_equipment_bom_model on asset.equipment_bom(model_id);
create index ix_equipment_bom_u8_inv_code on asset.equipment_bom(u8_inv_code);
revoke all on asset.equipment_bom from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname = 'eam_app') then
        revoke all on asset.equipment_bom from eam_app;
        grant select, insert, update on asset.equipment_bom to eam_app;
    end if;
end;
$$;
