-- Q-593：每个成功来源行都有独立回执；业务批次与事务分片无关。
create table asset.equipment_import_receipt (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid not null,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    job_id uuid not null,
    source_sha256 varchar(64) not null,
    sheet_index integer not null,
    sheet_name varchar(50) not null,
    row_no integer not null,
    row_sha256 varchar(64) not null,
    batch_code varchar(64),
    tag_no varchar(50) not null,
    equipment_id uuid not null references asset.equipment(id) on delete restrict,
    equip_code varchar(12) not null,
    location_id uuid not null references asset.location(id) on delete restrict,
    installation_id uuid not null references asset.install_hist(id) on delete restrict,
    written_version integer not null,
    action varchar(12) not null check (action in ('CREATED','UPDATED','REPLAYED')),
    constraint ux_equipment_import_source unique(job_id,sheet_index,row_no)
);
create unique index ux_equipment_import_batch_tag on asset.equipment_import_receipt(created_by,batch_code,tag_no)
    where action='CREATED';
create index ix_equipment_import_initial_tag on asset.equipment_import_receipt(tag_no)
    where action='CREATED';
create unique index ux_equipment_import_written on asset.equipment_import_receipt(created_by,row_sha256)
    where action in ('CREATED','UPDATED');
revoke all on asset.equipment_import_receipt from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant select,insert on asset.equipment_import_receipt to eam_app;
    end if;
end;
$$;
