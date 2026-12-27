-- WP-3.3 / B03 §3.6、§4.2、§9。发现与操作原件只追加，留存各支路的真实承接状态。
insert into sys.cfg_param(code,module_code,name,value_type,default_value,description)
values('inspection.trend.rise-count','inspection','巡检趋势连续上升次数','INTEGER','3','检查项未配置时的连续上升次数')
on conflict(code) do nothing;

create table inspection.anomaly (
    id uuid primary key default uuidv7(), created_at timestamptz not null, created_by uuid,
    updated_at timestamptz not null, updated_by uuid, version integer not null default 0,
    sync_seq bigint not null, doc_no varchar(40) not null unique,
    status varchar(12) not null default 'PENDING'
        check(status in ('PENDING','OBSERVING','HANDLING','ELIMINATED','CLOSED','INVALID')),
    level varchar(8) not null check(level in ('WARN','ALARM','URGENT')),
    source varchar(20) not null, equipment_id uuid, location_id uuid, unit_id uuid,
    owner_org_id uuid not null, specialty_code varchar(32), domain_code varchar(32),
    check_item_id uuid, item_name varchar(100), point_code varchar(20),
    phenomenon_code varchar(40), description text, first_found_at timestamptz not null,
    last_found_at timestamptz not null, latest_received_at timestamptz not null,
    occurrence_count integer not null default 1 check(occurrence_count>0),
    latest_occurrence_id uuid not null, latest_value text, latest_photo_ids uuid[] not null,
    reporter_id uuid not null, handle_deadline timestamptz, escalated boolean not null default false,
    observed_at timestamptz, observe_until timestamptz, due_notified boolean not null default false,
    handling_mode varchar(16), handling_doc_type varchar(40), handling_doc_id uuid,
    handling_doc_no varchar(40), handled_by uuid, handled_at timestamptz, handle_comment text,
    closed_at timestamptz, rule_versions jsonb not null, dual_branch boolean not null default false,
    check(equipment_id is not null or location_id is not null),
    check(equipment_id is null or domain_code is not null),
    check(point_code is null or (point_code<>'' and check_item_id is not null)),
    check(status<>'OBSERVING' or (observed_at is not null and observe_until is not null))
);
create unique index ux_anomaly_open on inspection.anomaly(equipment_id,check_item_id,coalesce(point_code,''))
    where status in ('PENDING','HANDLING','OBSERVING') and equipment_id is not null and check_item_id is not null;
create index ix_anomaly_owner on inspection.anomaly(owner_org_id,status,last_found_at desc);
create index ix_anomaly_deadline on inspection.anomaly(handle_deadline) where status='PENDING' and not escalated;
create index ix_anomaly_observe on inspection.anomaly(observe_until) where status='OBSERVING' and not due_notified;
create index ix_anomaly_sync on inspection.anomaly(sync_seq);
create trigger tr_anomaly_sync before insert or update on inspection.anomaly
    for each row execute function sys.touch_sync_seq();

create table inspection.anomaly_occurrence (
    id uuid primary key default uuidv7(), anomaly_id uuid not null references inspection.anomaly(id),
    record_id uuid unique references inspection.record_key(id), task_id uuid references inspection.task(id),
    op_id uuid, device_id uuid, channel varchar(12) not null, source varchar(20) not null,
    found_at timestamptz not null, received_at timestamptz not null, time_suspect boolean not null,
    level varchar(8) not null, original_level varchar(8), value text, unit_code varchar(20),
    item_version integer, phenomenon_code varchar(40), description text, photo_ids uuid[] not null,
    person_id uuid not null, policy jsonb not null, trend jsonb,
    check ((record_id is null)=(task_id is null))
);
create index ix_anomaly_occurrence_found on inspection.anomaly_occurrence(anomaly_id,found_at,received_at);
create index ix_anomaly_occurrence_op on inspection.anomaly_occurrence(op_id);
create table inspection.anomaly_action (
    id uuid primary key default uuidv7(), anomaly_id uuid not null references inspection.anomaly(id),
    version integer not null, action varchar(40) not null, from_status varchar(12), to_status varchar(12) not null,
    actor_id uuid, person_id uuid, device_id uuid, op_id uuid, acted_at timestamptz not null,
    received_at timestamptz not null, time_suspect boolean not null, comment text, observe_until timestamptz,
    photo_ids uuid[] not null, occurrence_id uuid references inspection.anomaly_occurrence(id),
    unique(anomaly_id,version)
);
create table inspection.anomaly_branch (
    id uuid primary key default uuidv7(), anomaly_id uuid not null references inspection.anomaly(id),
    occurrence_id uuid not null references inspection.anomaly_occurrence(id),
    target_type varchar(40) not null check(target_type in ('WO','HAZARD')),
    request varchar(20) not null, requested_at timestamptz not null, requested_by uuid,
    stage varchar(32) not null, target_id uuid, target_no varchar(40), linked_at timestamptz,
    state_at timestamptz, active boolean not null default true,
    check((target_id is null)=(linked_at is null))
);
create unique index ux_anomaly_branch_open on inspection.anomaly_branch(anomaly_id,target_type) where active;
create unique index ux_anomaly_branch_target on inspection.anomaly_branch(anomaly_id,target_type,target_id)
    where target_id is not null;
create index ix_anomaly_branch_state on inspection.anomaly_branch(target_type,target_id) where active;
create index ix_anomaly_branch_origin on inspection.anomaly_branch(occurrence_id);

revoke all on inspection.anomaly,inspection.anomaly_occurrence,inspection.anomaly_action,
    inspection.anomaly_branch from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        revoke all on inspection.anomaly,inspection.anomaly_occurrence,inspection.anomaly_action,
            inspection.anomaly_branch from eam_app;
        grant select,insert on inspection.anomaly_occurrence,inspection.anomaly_action to eam_app;
        grant select,insert,update on inspection.anomaly,inspection.anomaly_branch to eam_app;
    end if;
end;
$$;
