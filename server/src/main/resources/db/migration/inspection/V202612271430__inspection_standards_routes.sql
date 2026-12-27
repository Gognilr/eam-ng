-- WP-3.1 / B03 §9。归属与分类由引用方 API 校验，历史成员按父版本保存。
create schema if not exists inspection;
create table inspection.class_std_item (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid,
    version integer not null default 0,
    class_id uuid not null references asset.equip_class(id) on delete restrict,
    layer varchar(12) not null check (layer in ('PATROL','SPOT','PRECISION','CARE','CARE_JOINT')),
    code varchar(40) not null, name varchar(100) not null,
    item_type varchar(10) not null check(item_type in ('MEASURE','OBSERVE','COUNT','TEXT','PHOTO')),
    points jsonb not null check(jsonb_typeof(points)='array'),
    unit_code varchar(20),
    warn_low numeric(18,6), warn_high numeric(18,6), alarm_low numeric(18,6), alarm_high numeric(18,6),
    count_level varchar(8), phenomena jsonb not null check(jsonb_typeof(phenomena)='array'),
    applicable_states varchar(16)[] not null check(cardinality(applicable_states)>0),
    method_code varchar(32), tool varchar(100), ref_tag varchar(50),
    photo_rule varchar(12) not null check(photo_rule in ('ALWAYS','ON_ABNORMAL','NEVER')),
    leak_kind varchar(8), trend_rise_count integer, trend_rate_pct numeric(7,3),
    sort integer not null, enabled boolean not null,
    unique(class_id,code)
);
create table inspection.equip_check_item (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid,
    version integer not null default 0,
    sync_seq bigint not null,
    equipment_id uuid not null references asset.equipment(id) on delete restrict,
    source_std_item_id uuid references inspection.class_std_item(id) on delete restrict,
    source_version integer, customized boolean not null,
    layer varchar(12) not null check (layer in ('PATROL','SPOT','PRECISION','CARE','CARE_JOINT')),
    code varchar(40) not null, name varchar(100) not null,
    item_type varchar(10) not null check(item_type in ('MEASURE','OBSERVE','COUNT','TEXT','PHOTO')),
    points jsonb not null check(jsonb_typeof(points)='array'),
    unit_code varchar(20),
    warn_low numeric(18,6), warn_high numeric(18,6), alarm_low numeric(18,6), alarm_high numeric(18,6),
    count_level varchar(8), phenomena jsonb not null check(jsonb_typeof(phenomena)='array'),
    applicable_states varchar(16)[] not null check(cardinality(applicable_states)>0),
    method_code varchar(32), tool varchar(100), ref_tag varchar(50),
    photo_rule varchar(12) not null check(photo_rule in ('ALWAYS','ON_ABNORMAL','NEVER')),
    leak_kind varchar(8), trend_rise_count integer, trend_rate_pct numeric(7,3),
    sort integer not null, enabled boolean not null,
    check ((source_std_item_id is null)=(source_version is null)),
    unique(equipment_id,code), unique(equipment_id,source_std_item_id)
);
create index ix_equip_check_item_source on inspection.equip_check_item(source_std_item_id);
create table inspection.checkpoint (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid,
    version integer not null default 0,
    sync_seq bigint not null,
    code varchar(40) unique not null, name varchar(100) not null,
    owner_org_id uuid not null references sys.org_unit(id) on delete restrict,
    enabled boolean not null,
    location_id uuid not null references asset.location(id) on delete restrict,
    nfc_uid varchar(32) unique check(nfc_uid ~ '^([A-F0-9]{2}){1,16}$'),
    nfc_bound_at timestamptz, nfc_bound_by uuid references sys.iam_user(id) on delete restrict,
    check ((nfc_uid is null)=(nfc_bound_at is null) and (nfc_uid is null)=(nfc_bound_by is null))
);
create table inspection.route (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid,
    version integer not null default 0,
    sync_seq bigint not null,
    code varchar(40) unique not null, name varchar(100) not null,
    owner_org_id uuid not null references sys.org_unit(id) on delete restrict,
    enabled boolean not null,
    layer varchar(12) not null check(layer in ('PATROL','SPOT','PRECISION','CARE','CARE_JOINT')),
    team_org_id uuid not null references sys.org_unit(id) on delete restrict,
    min_point_interval_sec integer check(min_point_interval_sec>=0)
);
create table inspection.route_point (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid,
    version integer not null default 0,
    sync_seq bigint not null,
    route_id uuid not null references inspection.route(id) on delete restrict,
    route_version integer not null,
    seq integer not null check(seq>0),
    checkpoint_id uuid not null references inspection.checkpoint(id) on delete restrict,
    min_sec_from_prev integer check(min_sec_from_prev>=0),
    unique(route_id,route_version,seq)
);
create table inspection.route_point_equipment (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid,
    version integer not null default 0,
    sync_seq bigint not null,
    route_point_id uuid not null references inspection.route_point(id) on delete restrict,
    equipment_id uuid not null references asset.equipment(id) on delete restrict,
    seq integer not null check(seq>0),
    unique(route_point_id,equipment_id), unique(route_point_id,seq)
);
create table inspection.obj_group (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid,
    version integer not null default 0,
    sync_seq bigint not null,
    code varchar(40) unique not null, name varchar(100) not null,
    owner_org_id uuid not null references sys.org_unit(id) on delete restrict,
    enabled boolean not null,
    layer varchar(12) not null check(layer in ('SPOT','PRECISION','CARE','CARE_JOINT')),
    checkpoint_id uuid references inspection.checkpoint(id) on delete restrict
);
create table inspection.obj_group_equipment (
    group_id uuid not null references inspection.obj_group(id) on delete restrict,
    group_version integer not null,
    equipment_id uuid not null references asset.equipment(id) on delete restrict,
    seq integer not null check(seq>0),
    primary key(group_id,group_version,equipment_id), unique(group_id,group_version,seq)
);

create trigger tr_equip_check_item_sync before insert or update on inspection.equip_check_item
    for each row execute function sys.touch_sync_seq();
create index ix_equip_check_item_sync on inspection.equip_check_item(sync_seq);
create trigger tr_checkpoint_sync before insert or update on inspection.checkpoint
    for each row execute function sys.touch_sync_seq();
create index ix_checkpoint_sync on inspection.checkpoint(sync_seq);
create trigger tr_route_sync before insert or update on inspection.route
    for each row execute function sys.touch_sync_seq();
create index ix_route_sync on inspection.route(sync_seq);
create trigger tr_route_point_sync before insert or update on inspection.route_point
    for each row execute function sys.touch_sync_seq();
create index ix_route_point_sync on inspection.route_point(sync_seq);
create trigger tr_route_point_equipment_sync before insert or update on inspection.route_point_equipment
    for each row execute function sys.touch_sync_seq();
create index ix_route_point_equipment_sync on inspection.route_point_equipment(sync_seq);
create trigger tr_obj_group_sync before insert or update on inspection.obj_group
    for each row execute function sys.touch_sync_seq();
create index ix_obj_group_sync on inspection.obj_group(sync_seq);
create trigger tr_equip_check_item_disabled after update of enabled on inspection.equip_check_item
    for each row when(old.enabled and not new.enabled)
    execute function sys.record_sync_tombstone('insp.equip-item');
create trigger tr_checkpoint_disabled after update of enabled on inspection.checkpoint
    for each row when(old.enabled and not new.enabled)
    execute function sys.record_sync_tombstone('insp.route');
create trigger tr_route_disabled after update of enabled on inspection.route
    for each row when(old.enabled and not new.enabled)
    execute function sys.record_sync_tombstone('insp.route');
create trigger tr_obj_group_disabled after update of enabled on inspection.obj_group
    for each row when(old.enabled and not new.enabled)
    execute function sys.record_sync_tombstone('insp.route');

create table inspection.import_reference (
    job_id uuid not null, actor_id uuid not null, source_hash varchar(64) not null,
    doc_type varchar(40) not null, target_id uuid not null, result_id uuid not null,
    primary key(job_id,result_id)
);
create table inspection.creation_receipt (
    equipment_id uuid primary key references asset.equipment(id) on delete restrict,
    class_id uuid not null references asset.equip_class(id) on delete restrict,
    event_at timestamptz not null, consumed_at timestamptz not null
);
create table inspection.propagation_preview (
    id uuid primary key default uuidv7(), created_by uuid not null,
    created_at timestamptz not null, item_id uuid not null references inspection.class_std_item(id) on delete restrict,
    item_version integer not null, binding varchar(64) not null, affected integer not null,
    applied_at timestamptz, result_binding varchar(64)
);
create table inspection.write_receipt (
    id uuid primary key default uuidv7(), created_at timestamptz not null,
    actor_id uuid not null, device_id uuid, request_key uuid not null,
    action varchar(40) not null, binding varchar(64) not null, result_id uuid not null,
    result_version integer not null
);
create unique index ux_write_receipt_mobile on inspection.write_receipt(request_key) where device_id is not null;
create unique index ux_write_receipt_web on inspection.write_receipt(actor_id,request_key) where device_id is null;

revoke all on schema inspection from public;
revoke all on all tables in schema inspection from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant usage on schema inspection to eam_app;
        grant select,insert on all tables in schema inspection to eam_app;
        grant update on inspection.class_std_item, inspection.equip_check_item, inspection.checkpoint,
            inspection.route, inspection.obj_group to eam_app;
        grant update(applied_at,result_binding) on inspection.propagation_preview to eam_app;
    end if;
end;
$$;
