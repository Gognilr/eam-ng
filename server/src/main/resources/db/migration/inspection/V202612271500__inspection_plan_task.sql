-- WP-3.1 / B03 §3.3、4、9。仅本模块的计划、任务原版及任务打卡，不补造历史窗口。
-- 09 §15.5 / Q-007。参数包只能更新已登记的键，已有企业配置原样保留。
insert into sys.cfg_param(code,module_code,name,value_type,default_value,description)
values('inspection.shifts','inspection','巡检班次起点与车间覆盖','JSON',
       '{"starts":["08:00","16:00","00:00"],"overrides":{}}','Q-007、09 第 15.5 节；按属地车间组织编号覆盖')
on conflict(code) do nothing;

create table inspection.plan (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    sync_seq bigint not null,
    code varchar(40) not null unique, name varchar(100) not null,
    target_kind varchar(10) not null, target_version integer not null check(target_version>=0),
    route_id uuid references inspection.route(id) on delete restrict,
    obj_group_id uuid references inspection.obj_group(id) on delete restrict,
    position_group_id uuid references asset.position_group(id) on delete restrict,
    layer varchar(12) not null check(layer in ('PATROL','SPOT','PRECISION','CARE','CARE_JOINT')),
    freq_kind varchar(16) not null check(freq_kind in ('EVERY_N_HOURS','TIMES_OF_DAY','PER_SHIFT','DAILY','WEEKLY','MONTHLY','EVENT')),
    freq_params jsonb not null, window_minutes integer not null check(window_minutes>0),
    owner_org_id uuid not null references sys.org_unit(id) on delete restrict,
    unit_id uuid references asset.location(id) on delete restrict,
    exec_org_id uuid references sys.org_unit(id) on delete restrict,
    exec_post_id uuid references sys.org_post(id) on delete restrict,
    exec_post_org_id uuid references sys.org_unit(id) on delete restrict,
    nfc_required boolean not null, risk_check boolean not null default false, risk_measure_id uuid,
    valid_from date not null, valid_to date, enabled boolean not null,
    paused boolean not null default false, pause_reason varchar(200),
    unit_paused boolean not null default false, unit_pause_reason varchar(200),
    keep_through timestamptz, definition jsonb not null, target_snapshot jsonb not null,
    check (num_nonnulls(route_id,obj_group_id,position_group_id)=1 and
        case target_kind when 'ROUTE' then route_id is not null when 'OBJ_GROUP' then obj_group_id is not null
             when 'SWITCH' then position_group_id is not null else false end),
    check (num_nonnulls(exec_org_id,exec_post_id)=1 and (exec_post_id is null)=(exec_post_org_id is null)),
    check (valid_to is null or valid_from<=valid_to),
    check (freq_kind<>'EVENT' or unit_id is not null),
    check (paused=(pause_reason is not null) and unit_paused=(unit_pause_reason is not null)),
    check (not unit_paused or unit_id is not null)
);
create index ix_plan_unit on inspection.plan(unit_id,id);
create index ix_plan_exec on inspection.plan(exec_org_id);
create index ix_plan_post on inspection.plan(exec_post_id);
create index ix_plan_owner on inspection.plan(owner_org_id,code);
create index ix_plan_sync on inspection.plan(sync_seq);
create trigger tr_plan_sync before insert or update on inspection.plan
    for each row execute function sys.touch_sync_seq();

create table inspection.task (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    sync_seq bigint not null,
    plan_id uuid not null references inspection.plan(id) on delete restrict, plan_version integer not null,
    plan_name varchar(100) not null, layer varchar(12) not null, target_kind varchar(10) not null,
    route_id uuid references inspection.route(id) on delete restrict,
    obj_group_id uuid references inspection.obj_group(id) on delete restrict,
    position_group_id uuid references asset.position_group(id) on delete restrict,
    owner_org_id uuid not null references sys.org_unit(id) on delete restrict,
    unit_id uuid references asset.location(id) on delete restrict,
    exec_org_id uuid references sys.org_unit(id) on delete restrict,
    exec_post_id uuid references sys.org_post(id) on delete restrict,
    exec_post_org_id uuid references sys.org_unit(id) on delete restrict,
    window_start timestamptz not null, window_end timestamptz not null,
    status varchar(16) not null default 'PENDING'
        check(status in ('PENDING','IN_PROGRESS','COMPLETED','COMPLETED_LATE','MISSED','CANCELLED')),
    started_at timestamptz, completed_at timestamptz, executor_id uuid,
    point_total integer not null, point_done integer not null default 0,
    item_total integer not null, item_done integer not null default 0,
    abnormal_count integer not null default 0, suspicious boolean not null default false,
    risk_check boolean not null default false, event_id uuid, snapshot jsonb not null,
    withdrawn_at timestamptz, withdraw_reason varchar(40),
    check (window_end>window_start),
    check (num_nonnulls(exec_org_id,exec_post_id)=1 and (exec_post_id is null)=(exec_post_org_id is null)),
    check ((status='CANCELLED')=(withdrawn_at is not null) and (withdrawn_at is null)=(withdraw_reason is null)),
    check (num_nonnulls(route_id,obj_group_id,position_group_id)=1 and
        case target_kind when 'ROUTE' then route_id is not null when 'OBJ_GROUP' then obj_group_id is not null
             when 'SWITCH' then position_group_id is not null else false end)
);
create unique index ux_task_window on inspection.task(plan_id,window_start) where status<>'CANCELLED';
create unique index ux_task_event on inspection.task(plan_id,event_id) where event_id is not null and status<>'CANCELLED';
create index ix_task_exec on inspection.task(exec_org_id,window_start);
create index ix_task_post on inspection.task(exec_post_id,window_start);
create index ix_task_status on inspection.task(status,window_end);
create index ix_task_owner on inspection.task(owner_org_id,window_start);
create index ix_task_route on inspection.task(route_id,window_start);
create index ix_task_sync on inspection.task(sync_seq);
create trigger tr_task_sync before insert or update on inspection.task
    for each row execute function sys.touch_sync_seq();
create trigger tr_task_withdrawn after update of status on inspection.task
    for each row when(old.status<>'CANCELLED' and new.status='CANCELLED')
    execute function sys.record_sync_tombstone('insp.task');

create table inspection.task_point (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    sync_seq bigint not null, task_id uuid not null references inspection.task(id) on delete restrict,
    seq integer not null check(seq>0),
    checkpoint_id uuid not null references inspection.checkpoint(id) on delete restrict,
    checkpoint_version integer not null, nfc_uid varchar(32),
    status varchar(16) not null default 'PENDING' check(status in ('PENDING','DONE','NFC_ABNORMAL','MISSED')),
    checkin_at timestamptz, nfc_uid_read varchar(32), person_id uuid, too_fast boolean not null default false,
    device_id uuid, unique(task_id,seq)
);
create index ix_task_point_sync on inspection.task_point(sync_seq);
create trigger tr_task_point_sync before insert or update on inspection.task_point
    for each row execute function sys.touch_sync_seq();

revoke all on inspection.plan, inspection.task, inspection.task_point from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant select,insert on inspection.plan, inspection.task, inspection.task_point to eam_app;
        grant update on inspection.plan to eam_app;
        grant update(updated_at,updated_by,version,status,started_at,completed_at,executor_id,point_done,
                     item_done,abnormal_count,suspicious,withdrawn_at,withdraw_reason) on inspection.task to eam_app;
        grant update(updated_at,updated_by,version,status,checkin_at,nfc_uid_read,person_id,too_fast,device_id)
            on inspection.task_point to eam_app;
    end if;
end;
$$;
