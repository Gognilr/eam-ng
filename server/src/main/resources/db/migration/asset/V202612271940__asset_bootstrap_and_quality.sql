-- 导入只预留来源原件，位置、安装和档案在核准后同事务建立。
create table asset.pipeline_position_plan (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null, created_by uuid not null,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    job_id uuid not null, source_sha256 char(64) not null,
    sheet_index integer not null, row_no integer not null,
    unit_id uuid not null references asset.location(id), area_id uuid not null references asset.location(id),
    class_id uuid not null references asset.equip_class(id),
    unit_code varchar(20) not null, area_code varchar(20) not null,
    position_code varchar(20) not null, tag_no varchar(50) not null,
    unique (job_id,sheet_index,row_no)
);
create index ix_pipeline_plan_source on asset.pipeline_position_plan(created_by,source_sha256);

create table asset.bom_import_scope (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null, created_by uuid not null,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    job_id uuid not null, source_sha256 char(64) not null,
    equipment_id uuid references asset.equipment(id), installation_id uuid references asset.install_hist(id),
    class_id uuid references asset.equip_class(id),
    check ((equipment_id is not null and installation_id is not null and class_id is null)
        or (equipment_id is null and installation_id is null and class_id is not null)),
    unique nulls not distinct (job_id,equipment_id,installation_id,class_id)
);
create index ix_bom_scope_source on asset.bom_import_scope(created_by,source_sha256);

create table asset.bom_import_receipt (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null, created_by uuid not null,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    job_id uuid not null, source_sha256 char(64) not null,
    sheet_index integer not null, sheet_name text not null, row_no integer not null,
    row_sha256 char(64) not null, parent_sha256 char(64) not null,
    replayed boolean not null,
    bom_id uuid not null references asset.equipment_bom(id),
    parent_id uuid not null, parent_version integer not null,
    installation_id uuid references asset.install_hist(id), written_version integer not null,
    audit_id uuid not null, unique (job_id,sheet_index,row_no)
);
create unique index ux_bom_first_write on asset.bom_import_receipt(created_by,row_sha256) where not replayed;
create index ix_bom_import_source on asset.bom_import_receipt(created_by,row_sha256);

-- 派生快照只记计数，不留设备名称、人员或参数内容。
create table asset.quality_daily (
    day date not null, unit_id uuid, class_id uuid not null,
    captured_at timestamptz not null, counts jsonb not null,
    unique nulls not distinct (day,unit_id,class_id)
);

revoke all on asset.bom_import_scope,asset.pipeline_position_plan,asset.bom_import_receipt,asset.quality_daily from public;
grant select,insert on asset.bom_import_scope,asset.pipeline_position_plan,asset.bom_import_receipt to eam_app;
grant select,insert on asset.quality_daily to eam_app;
