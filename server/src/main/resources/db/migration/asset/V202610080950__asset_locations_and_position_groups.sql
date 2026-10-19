-- WP-2.1：B01第9节；Q-430。业务与属地历史不授物理删除权限。
create schema if not exists asset;

create table asset.position_group (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    code varchar(40) not null unique,
    name varchar(100) not null,
    unit_id uuid,
    max_parallel_maint integer not null default 1,
    remark varchar(200)
);

create table asset.location (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    sync_seq bigint not null,
    parent_id uuid references asset.location(id) on delete restrict,
    path varchar(1000) not null,
    depth integer not null,
    node_type varchar(10) not null,
    code varchar(20) not null unique,
    tag_no varchar(50),
    name varchar(100) not null,
    main_item_no varchar(20),
    relation_type varchar(12),
    owner_org_id uuid references sys.org_unit(id) on delete restrict,
    effective_owner_org_id uuid references sys.org_unit(id) on delete restrict,
    unit_id uuid references asset.location(id) on delete restrict,
    position_group_id uuid references asset.position_group(id) on delete restrict,
    inspection_point boolean not null default false,
    tag_source varchar(12) not null default 'DESIGN',
    supplement_basis varchar(300),
    description varchar(300),
    sort integer not null default 0,
    status varchar(10) not null default 'ACTIVE',
    constraint ck_location_node_type check (node_type in ('SITE','UNIT','AREA','TAG','SUB_TAG')),
    constraint ck_location_status check (status in ('ACTIVE','DISABLED')),
    constraint ck_location_tag_required check (node_type not in ('TAG','SUB_TAG') or tag_no is not null),
    constraint ck_location_tag_format check (tag_no is null or tag_no ~ '^[A-Z0-9-]+$'),
    constraint ck_location_tag_source check (tag_source in ('DESIGN','SUPPLEMENT')),
    constraint ck_location_supplement_basis check (tag_source <> 'SUPPLEMENT' or (supplement_basis is not null and btrim(supplement_basis) <> '')),
    constraint ck_location_depth check (depth > 0)
);

alter table asset.position_group add constraint fk_position_group_location
    foreign key (unit_id) references asset.location(id) on delete restrict;
create index ix_position_group_unit_id on asset.position_group(unit_id);
create unique index ux_location_tag_no_active on asset.location(tag_no)
    where tag_no is not null and status='ACTIVE';
create index ix_location_parent_id on asset.location(parent_id);
create index ix_location_path on asset.location(path text_pattern_ops);
create index ix_location_owner_org_id on asset.location(owner_org_id);
create index ix_location_effective_owner_org_id on asset.location(effective_owner_org_id);
create index ix_location_unit_id on asset.location(unit_id);
create index ix_location_position_group_id on asset.location(position_group_id);
create index ix_location_tag_no_trgm on asset.location using gin(tag_no gin_trgm_ops);
create trigger tr_location_touch_sync_seq before insert or update on asset.location
    for each row execute function sys.touch_sync_seq();

create table asset.location_owner_hist (
    id uuid primary key default uuidv7(),
    location_id uuid not null references asset.location(id) on delete restrict,
    old_owner_org_id uuid references sys.org_unit(id) on delete restrict,
    new_owner_org_id uuid references sys.org_unit(id) on delete restrict,
    affected_count integer not null,
    reason varchar(300) not null,
    changed_by uuid not null,
    changed_at timestamptz not null default now()
);
create index ix_location_owner_hist_location_id_changed_at on asset.location_owner_hist(location_id,changed_at desc);
create index ix_location_owner_hist_old_owner_org_id on asset.location_owner_hist(old_owner_org_id);
create index ix_location_owner_hist_new_owner_org_id on asset.location_owner_hist(new_owner_org_id);

revoke all on schema asset from public;
revoke all on asset.location, asset.position_group, asset.location_owner_hist from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant usage on schema asset to eam_app;
        revoke all on asset.location, asset.position_group, asset.location_owner_hist from eam_app;
        grant select,insert,update on asset.location, asset.position_group to eam_app;
        grant select,insert on asset.location_owner_hist to eam_app;
    end if;
end;
$$;
