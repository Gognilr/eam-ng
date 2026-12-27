-- WP-2.5、2.8 Q-692 原人原机现场核对来源。只在本人明确提交后关联同号正式单。
create table asset.verify_source (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null,
    created_by uuid not null,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    entity_id uuid not null unique,
    device_id uuid not null,
    local_op_id uuid unique,
    first_op_id uuid not null unique,
    origin jsonb not null check(jsonb_typeof(origin)='object'),
    record_id uuid unique references asset.verify_record(id) on delete restrict,
    constraint ck_verify_source_link check (
        (record_id is null and version=0 and updated_by is null and updated_at is null)
        or (record_id is not null and id=record_id and version=1
            and updated_by is not null and updated_by=created_by and updated_at is not null))
);
revoke all on asset.verify_source from public,eam_app;
grant select,insert,update(record_id,version,updated_by,updated_at) on asset.verify_source to eam_app;
