-- Q-593、Q-686/687：只追加 T12 成功来源，不改历史评估或已发布迁移。
create table asset.criticality_import_receipt (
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
    equipment_version integer not null,
    assessment_id uuid not null unique references asset.criticality_assessment(id) on delete restrict,
    assessment_date date not null,
    class_id uuid not null references asset.equip_class(id) on delete restrict,
    class_version integer not null,
    force_criticality char(1),
    audit_id uuid not null,
    constraint ux_criticality_import_source unique(job_id,sheet_index,row_no),
    constraint ux_criticality_import_row unique(created_by,row_sha256),
    constraint ux_criticality_import_day unique(equipment_id,assessment_date)
);
create index ix_criticality_import_file on asset.criticality_import_receipt(created_by,source_sha256);
-- 另存或混合重传的私有任务文件仍须按原回执中的对象检查范围。
create table asset.criticality_import_result_ref (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null,
    created_by uuid not null,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    job_id uuid not null,
    receipt_id uuid not null references asset.criticality_import_receipt(id) on delete restrict,
    constraint ux_criticality_import_result unique(job_id,receipt_id)
);
revoke all on asset.criticality_import_result_ref from public;
revoke all on asset.criticality_import_receipt from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant select,insert on asset.criticality_import_receipt to eam_app;
        grant select,insert on asset.criticality_import_result_ref to eam_app;
    end if;
end;
$$;
