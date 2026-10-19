-- WP-2.2：B01第9节；Q-439。保留停用数据，不授物理删除权限。
create table asset.equip_class (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    sync_seq bigint not null,
    parent_id uuid references asset.equip_class(id) on delete restrict,
    path varchar(1000) not null,
    level smallint not null,
    code varchar(40) not null unique,
    name varchar(100) not null,
    domain_code varchar(32) not null default 'PRODUCTION',
    specialty_code varchar(32),
    tag_prefix varchar(8),
    force_criticality char(1),
    default_se_kind varchar(32),
    sort integer not null default 0,
    enabled boolean not null default true,
    constraint ck_equip_class_level check (level between 1 and 3),
    constraint ck_equip_class_root check (parent_id is not null or (level=1 and specialty_code is not null and btrim(specialty_code) <> '')),
    constraint ck_equip_class_domain check (btrim(domain_code) <> '')
);
create index ix_equip_class_parent_id on asset.equip_class(parent_id);
create index ix_equip_class_path on asset.equip_class(path text_pattern_ops);
create trigger tr_equip_class_touch_sync_seq before insert or update on asset.equip_class
    for each row execute function sys.touch_sync_seq();

create table asset.class_part (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    sync_seq bigint not null,
    class_id uuid not null references asset.equip_class(id) on delete restrict,
    code varchar(40) not null,
    name varchar(100) not null,
    sort integer not null default 0,
    enabled boolean not null default true,
    constraint ux_class_part_class_code unique(class_id,code)
);
create trigger tr_class_part_touch_sync_seq before insert or update on asset.class_part
    for each row execute function sys.touch_sync_seq();

create table asset.manufacturer (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    sync_seq bigint not null,
    name varchar(200) not null unique,
    short_name varchar(50),
    country varchar(50),
    contact varchar(300),
    remark varchar(300),
    enabled boolean not null default true
);
create trigger tr_manufacturer_touch_sync_seq before insert or update on asset.manufacturer
    for each row execute function sys.touch_sync_seq();

create table asset.model (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    sync_seq bigint not null,
    manufacturer_id uuid not null references asset.manufacturer(id) on delete restrict,
    model_no varchar(100) not null,
    class_id uuid not null references asset.equip_class(id) on delete restrict,
    common_attrs jsonb,
    attr_version_id uuid references sys.attr_template_version(id) on delete restrict,
    remark varchar(300),
    enabled boolean not null default true,
    constraint ux_model_manufacturer_model_no unique(manufacturer_id,model_no),
    constraint ck_model_common_attrs_object check (common_attrs is null or jsonb_typeof(common_attrs)='object')
);
create index ix_model_class_id on asset.model(class_id);
create index ix_model_attr_version_id on asset.model(attr_version_id);
create trigger tr_model_touch_sync_seq before insert or update on asset.model
    for each row execute function sys.touch_sync_seq();

revoke all on asset.equip_class, asset.class_part, asset.manufacturer, asset.model from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant usage on schema asset to eam_app;
        revoke all on asset.equip_class, asset.class_part, asset.manufacturer, asset.model from eam_app;
        grant select,insert,update on asset.equip_class, asset.class_part, asset.manufacturer, asset.model to eam_app;
    end if;
end;
$$;
