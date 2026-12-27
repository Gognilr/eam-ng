-- B01 §3.5、§9，WP-3.4。只有作废改变原事件，原始时间、来源和重放依据保留。
create table asset.run_event (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    sync_seq bigint not null,
    equipment_id uuid not null references asset.equipment(id) on delete restrict,
    event_type varchar(6) not null check (event_type in ('START','STOP')),
    occurred_at timestamptz not null,
    source varchar(16) not null check (source in ('MANUAL','INSPECTION','SWITCH_TASK','IMPORT','INFERRED')),
    source_doc_type varchar(40),
    source_doc_id uuid,
    source_action_id uuid,
    recorded_by uuid,
    device_time timestamptz,
    remark varchar(200),
    request_key uuid,
    request_data jsonb,
    voided boolean not null default false,
    void_reason varchar(200),
    void_key uuid,
    void_data jsonb,
    constraint ck_run_event_source check (
        (source='MANUAL' and source_doc_type is null and source_doc_id is null and source_action_id is null)
        or (source='INFERRED' and event_type='STOP' and source_doc_type is not null
            and source_doc_type='RUN_EVENT' and source_doc_id is not null and source_action_id is null)
        or (source in ('INSPECTION','SWITCH_TASK','IMPORT') and source_doc_type is not null
            and btrim(source_doc_type)<>'' and source_doc_id is not null and source_action_id is not null)
    ),
    constraint ck_run_event_request check (
        (request_key is null and request_data is null) or
        (request_key is not null and request_data is not null and jsonb_typeof(request_data)='object' and recorded_by is not null)
    ),
    constraint ck_run_event_void check (
        (not voided and void_reason is null and void_key is null and void_data is null)
        or (voided and void_reason is not null and btrim(void_reason)<>'' and updated_at is not null and updated_by is not null
            and ((void_key is null and void_data is null) or
                (void_key is not null and void_data is not null and jsonb_typeof(void_data)='object')))
    )
);
create index ix_run_event_equipment_time on asset.run_event(equipment_id, occurred_at desc, id desc);
create unique index ux_run_event_valid_time on asset.run_event(equipment_id, occurred_at) where not voided;
create unique index ux_run_event_request on asset.run_event(recorded_by, request_key) where request_key is not null;
create unique index ux_run_event_void on asset.run_event(updated_by, void_key) where void_key is not null;
create unique index ux_run_event_source on asset.run_event(source, source_doc_type, source_doc_id, source_action_id, equipment_id)
    where source_action_id is not null;
create trigger tr_run_event_touch_sync_seq before insert or update on asset.run_event
    for each row execute function sys.touch_sync_seq();

-- 不以已定标的 run_hours 列为累计依据。作废后已存在的失效日归零，不物理删除。
create table asset.runtime_daily (
    equipment_id uuid not null references asset.equipment(id) on delete restrict,
    day date not null,
    run_micros bigint not null check (run_micros >= 0),
    run_hours numeric(5,2) not null check (run_hours >= 0),
    start_count integer not null default 0 check (start_count >= 0),
    needs_review boolean not null default false,
    computed_at timestamptz not null default now(),
    primary key (equipment_id, day)
);

revoke all on asset.run_event, asset.runtime_daily from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        revoke all on asset.run_event, asset.runtime_daily from eam_app;
        grant select, insert on asset.run_event to eam_app;
        grant update(updated_by, updated_at, version, voided, void_reason, void_key, void_data) on asset.run_event to eam_app;
        grant select, insert, update on asset.runtime_daily to eam_app;
    end if;
end;
$$;
