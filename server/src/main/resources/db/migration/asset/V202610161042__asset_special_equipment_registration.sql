-- WP-2.4/Q-560：B01第9节登记原事实；不计算检验日期或改写父设备。
create table asset.special_equipment_reg (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    equipment_id uuid not null,
    reg_cert_no varchar(60),
    register_code varchar(60),
    device_code varchar(60),
    internal_no varchar(60),
    inspection_org varchar(200),
    last_inspection_date date,
    inspection_conclusion varchar(100),
    inspection_cycle_months integer,
    next_inspection_date date,
    next_date_manual boolean not null default false,
    safety_grade varchar(10),
    attrs jsonb,
    attr_version_id uuid,
    constraint fk_special_equipment_reg_equipment foreign key(equipment_id)
        references asset.equipment(id) on delete restrict
);
create unique index ux_special_equipment_reg_equipment_id
    on asset.special_equipment_reg(equipment_id);
create index ix_special_equipment_reg_next_inspection_date
    on asset.special_equipment_reg(next_inspection_date);
revoke all on asset.special_equipment_reg from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname = 'eam_app') then
        revoke all on asset.special_equipment_reg from eam_app;
        grant select, insert, update on asset.special_equipment_reg to eam_app;
    end if;
end;
$$;
