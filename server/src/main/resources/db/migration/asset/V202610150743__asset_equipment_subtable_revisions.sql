-- B01第9节；负责人Q-516、Q-530：修订追加保存，原行及其模板版本不回写。
create table asset.equipment_sub_revision (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    equipment_id uuid not null references asset.equipment(id) on delete restrict,
    subtable_code varchar(64) not null,
    revision_no integer not null,
    attr_version_id uuid not null references sys.attr_template_version(id) on delete restrict,
    row_count integer not null,
    constraint ux_equipment_sub_revision_number unique(equipment_id,subtable_code,revision_no),
    constraint ux_equipment_sub_revision_owner unique(id,equipment_id,subtable_code),
    constraint ck_equipment_sub_revision_number check(revision_no>0),
    constraint ck_equipment_sub_revision_count check(row_count>=0)
);

alter table asset.equipment_sub_row add column revision_id uuid;
alter table asset.equipment_sub_row add constraint fk_equipment_sub_row_revision
    foreign key(revision_id,equipment_id,subtable_code)
    references asset.equipment_sub_revision(id,equipment_id,subtable_code) on delete restrict;
alter table asset.equipment_sub_row drop constraint ux_equipment_sub_row;
create unique index ux_equipment_sub_row_baseline
    on asset.equipment_sub_row(equipment_id,subtable_code,row_no) where revision_id is null;
create unique index ux_equipment_sub_row_revision
    on asset.equipment_sub_row(revision_id,row_no) where revision_id is not null;

revoke all on asset.equipment_sub_revision from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        revoke all on asset.equipment_sub_revision from eam_app;
        grant select,insert,update on asset.equipment_sub_revision to eam_app;
    end if;
end;
$$;
