-- WP-2.3：B01第3.2/3.4/9节；Q-498。设备及履历保留，不授物理删除权限。
create table asset.equipment (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    sync_seq bigint not null,
    equip_code varchar(12) not null,
    name varchar(100) not null,
    class_id uuid not null references asset.equip_class(id) on delete restrict,
    specialty_code varchar(32) not null,
    domain_code varchar(32) not null default 'PRODUCTION',
    location_id uuid references asset.location(id) on delete restrict,
    tag_no varchar(50),
    owner_org_id uuid references sys.org_unit(id) on delete restrict,
    unit_id uuid references asset.location(id) on delete restrict,
    manufacturer_id uuid references asset.manufacturer(id) on delete restrict,
    model_id uuid references asset.model(id) on delete restrict,
    serial_no varchar(100),
    manufacture_date date,
    commission_date date,
    use_status varchar(16) not null,
    tech_status varchar(12) not null default 'GOOD',
    criticality char(1),
    criticality_at timestamptz,
    special_equipment boolean not null default false,
    se_kind_code varchar(32),
    se_catalog_code varchar(32),
    asset_category_code varchar(32),
    fin_asset_no varchar(50),
    design_tag_no varchar(50),
    dynamic_seal_count integer,
    static_seal_count integer,
    usage_blocked boolean not null default false,
    usage_block_reason varchar(200),
    running boolean not null default false,
    cumulative_runtime_hours numeric(12,1) not null default 0,
    last_run_event_at timestamptz,
    attrs jsonb,
    attr_version_id uuid references sys.attr_template_version(id) on delete restrict,
    qr_printed_at timestamptz,
    remark varchar(500),
    constraint ux_equipment_code unique(equip_code),
    constraint ck_equipment_use_status check (use_status in ('RUNNING','STANDBY','UNDER_REPAIR','OUTSOURCED','IDLE','SEALED','PENDING_SCRAP','SCRAPPED')),
    constraint ck_equipment_tech_status check (tech_status in ('GOOD','DEFECTIVE','BAD')),
    constraint ck_equipment_attrs_object check (attrs is null or jsonb_typeof(attrs)='object')
);
create unique index ux_equipment_location on asset.equipment(location_id) where location_id is not null;
create unique index ux_equipment_serial on asset.equipment(manufacturer_id,model_id,serial_no)
    where manufacturer_id is not null and model_id is not null and serial_no is not null;
create index ix_equipment_class_id on asset.equipment(class_id);
create index ix_equipment_owner_status on asset.equipment(owner_org_id,use_status);
create index ix_equipment_unit_id on asset.equipment(unit_id);
create index ix_equipment_serial_no on asset.equipment(serial_no);
create index ix_equipment_name_trgm on asset.equipment using gin(name gin_trgm_ops);
create index ix_equipment_tag_no_trgm on asset.equipment using gin(tag_no gin_trgm_ops);
create index ix_equipment_attrs on asset.equipment using gin(attrs jsonb_path_ops);
create trigger tr_equipment_touch_sync_seq before insert or update on asset.equipment
    for each row execute function sys.touch_sync_seq();

create table asset.equipment_sub_row (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    equipment_id uuid not null references asset.equipment(id) on delete restrict,
    subtable_code varchar(64) not null,
    row_no integer not null,
    data jsonb not null,
    attr_version_id uuid not null references sys.attr_template_version(id) on delete restrict,
    constraint ux_equipment_sub_row unique(equipment_id,subtable_code,row_no),
    constraint ck_equipment_sub_row_data_object check (jsonb_typeof(data)='object')
);

create table asset.install_hist (
    id uuid primary key default uuidv7(),
    equipment_id uuid not null references asset.equipment(id) on delete restrict,
    location_id uuid not null references asset.location(id) on delete restrict,
    installed_at timestamptz not null,
    removed_at timestamptz,
    install_source jsonb,
    remove_source jsonb,
    created_at timestamptz not null default now()
);
create index ix_install_hist_equipment_time on asset.install_hist(equipment_id,installed_at desc);
create index ix_install_hist_location_time on asset.install_hist(location_id,installed_at desc);

create table asset.equipment_event (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    equipment_id uuid not null references asset.equipment(id) on delete restrict,
    location_id uuid references asset.location(id) on delete restrict,
    event_type varchar(16) not null,
    record_type_code varchar(40),
    occurred_at timestamptz not null,
    title varchar(200) not null,
    description text,
    attrs jsonb,
    attr_version_id uuid references sys.attr_template_version(id) on delete restrict,
    source_doc_type varchar(40),
    source_doc_id uuid,
    source_doc_no varchar(40),
    operator_id uuid,
    operator_name varchar(50),
    voided boolean not null default false,
    void_reason varchar(300),
    constraint ck_equipment_event_attrs_object check (attrs is null or jsonb_typeof(attrs)='object')
);
create index ix_equipment_event_equipment_time on asset.equipment_event(equipment_id,occurred_at desc);
create index ix_equipment_event_source on asset.equipment_event(source_doc_type,source_doc_id);

revoke all on asset.equipment,asset.equipment_sub_row,asset.install_hist,asset.equipment_event from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant usage on schema asset to eam_app;
        revoke all on asset.equipment,asset.equipment_sub_row,asset.install_hist,asset.equipment_event from eam_app;
        grant select,insert,update on asset.equipment,asset.equipment_sub_row,asset.install_hist,asset.equipment_event to eam_app;
    end if;
end;
$$;
