-- Q-593 / B01 §10：登记保存和不可变来源回执同事务；原行重传不更新表。
create table asset.special_registration_import_receipt (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null,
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
    t07_receipt_id uuid references asset.equipment_import_receipt(id) on delete restrict,
    equipment_id uuid not null references asset.equipment(id) on delete restrict,
    location_id uuid not null references asset.location(id) on delete restrict,
    installation_id uuid not null references asset.install_hist(id) on delete restrict,
    registration_id uuid not null references asset.special_equipment_reg(id) on delete restrict,
    equipment_version integer not null,
    registration_version integer not null,
    action varchar(12) not null check (action in ('CREATED','UPDATED')),
    constraint ux_special_reg_import_source unique(job_id,sheet_index,row_no),
    constraint ux_special_reg_import_row unique(created_by,row_sha256)
);
revoke all on asset.special_registration_import_receipt from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant select,insert on asset.special_registration_import_receipt to eam_app;
    end if;
end;
$$;
