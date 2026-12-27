-- WP-3.2 / B03 §3.4–5。原任务版本、初判、现场时刻和服务器时刻分开保留。
insert into sys.cfg_param(code,module_code,name,value_type,default_value,description) values
 ('inspection.same-value-streak','inspection','巡检同值连续次数','INTEGER','5','B03 第 3.4 节，按设备、检查项和测点标记连续相同读数'),
 ('inspection.late-submit-hours','inspection','巡检补交小时数','INTEGER','2','B03 第 4.1 节，窗口结束后允许补交的小时数')
on conflict(code) do nothing;
insert into sys.cfg_feature_flag(code,module_code,name,enabled,description)
values('inspection.missed-penalty','inspection','漏检考核扣分',false,'关闭时只统计。开启须发布 INSP_PENALTY 规则')
on conflict(code) do nothing;

alter table inspection.task add column time_suspect boolean not null default false,
    add column nfc_abnormal_count integer not null default 0;
create table inspection.execution (
    op_id uuid primary key, task_id uuid not null references inspection.task(id),
    action varchar(32) not null check(action in ('insp.task.start','insp.point.checkin',
        'insp.nfc.abnormal','insp.record.submit','insp.task.complete')),
    seq integer not null check(seq>=0), task_point_id uuid references inspection.task_point(id),
    actor_id uuid not null, person_id uuid not null, device_id uuid not null,
    device_time timestamptz not null, received_at timestamptz not null, time_suspect boolean not null,
    timing varchar(20) not null, reason varchar(500), photos jsonb not null,
    check ((seq=0)=(action in ('insp.task.start','insp.task.complete'))),
    check ((reason is not null)=(action='insp.nfc.abnormal')),
    unique(task_id,seq,action)
);
create unique index ux_execution_tag on inspection.execution(task_id,seq)
    where action in ('insp.nfc.abnormal','insp.point.checkin');
create table inspection.submission_machine (
    op_id uuid not null references inspection.execution(op_id), equipment_id uuid not null,
    before_state varchar(16) not null, equip_state varchar(16) not null,
    equipment_version integer not null, run_event varchar(5) check(run_event in ('START','STOP')),
    expected integer not null check(expected>=0), primary key(op_id,equipment_id)
);
create table inspection.record_key (
    id uuid primary key, record_at timestamptz not null, task_id uuid not null references inspection.task(id),
    seq integer not null, equipment_id uuid not null, check_item_id uuid not null, point_code varchar(20),
    unique nulls not distinct(task_id,seq,equipment_id,check_item_id,point_code)
);
create table inspection.record (
    id uuid not null references inspection.record_key(id), record_at timestamptz not null,
    received_at timestamptz not null, task_id uuid references inspection.task(id),
    task_point_id uuid references inspection.task_point(id), seq integer not null,
    equipment_id uuid not null, check_item_id uuid not null, item_code varchar(40) not null,
    item_type varchar(10) not null, point_code varchar(20), layer varchar(12) not null, equip_state varchar(16) not null,
    value_num numeric(18,6), value_int integer check(value_int>=0), value_text varchar(500),
    observe_result varchar(8), phenomenon_code varchar(40), level varchar(8) not null
        check(level in ('NORMAL','WARN','ALARM','URGENT')), leak_kind varchar(8),
    photo_ids uuid[] not null, person_id uuid not null, device_id uuid, op_id uuid references inspection.execution(op_id),
    owner_org_id uuid not null, unit_id uuid, time_suspect boolean not null, same_value_flag boolean not null,
    source varchar(8) not null default 'APP', primary key(id,record_at)
) partition by range(record_at);
create index ix_record_item on inspection.record(equipment_id,check_item_id,point_code,record_at desc,id desc);
create index ix_record_series on inspection.record(equipment_id,item_code,point_code,record_at desc);
create index ix_record_task on inspection.record(task_id,seq);
create index ix_record_owner on inspection.record(owner_org_id,record_at);
create index ix_record_abnormal on inspection.record(record_at) where level<>'NORMAL';

-- 03 §8。尚无通用分区服务。函数不收参数，只创建本表的固定月份，运行账号无通用 DDL 权限。
create function inspection.ensure_record_months() returns void language plpgsql security definer
    set search_path=pg_catalog,pg_temp as $$
declare
    first_day date := date_trunc('month',current_timestamp at time zone 'Asia/Shanghai')::date;
    start_day date;
    relation_name text;
begin
    for i in -1..3 loop
        start_day := (first_day + make_interval(months=>i))::date;
        relation_name := 'record_' || to_char(start_day,'YYYYMM');
        if to_regclass(format('inspection.%I',relation_name)) is null then
            execute format('create table if not exists inspection.%I partition of inspection.record for values from (%L) to (%L)',
                relation_name, start_day::timestamp at time zone 'Asia/Shanghai',
                (start_day+interval '1 month') at time zone 'Asia/Shanghai');
            execute format('revoke all on inspection.%I from public',relation_name);
            if exists(select 1 from pg_roles where rolname='eam_app') then
                execute format('revoke all on inspection.%I from eam_app',relation_name);
            end if;
        end if;
    end loop;
end;
$$;
revoke all on function inspection.ensure_record_months() from public;
select inspection.ensure_record_months();
-- 异常终端时钟仍留原发现，不能据此提前关闭任务或改变考核归属。
create table inspection.record_default partition of inspection.record default;
create table inspection.assessment (
    id uuid primary key default uuidv7(), task_id uuid not null references inspection.task(id),
    kind varchar(16) not null check(kind in ('MISSED','COMPLETED','COMPLETED_LATE')),
    assessed_at timestamptz not null, completed_at timestamptz, executor_id uuid,
    timing varchar(20), time_suspect boolean not null, missed_points integer[] not null,
    missed_items jsonb not null, nfc_abnormal_count integer not null,
    item_total integer not null, item_done integer not null, penalty_enabled boolean not null,
    unique(task_id,kind)
);
create unique index ux_assessment_finish on inspection.assessment(task_id) where kind<>'MISSED';
create table inspection.penalty (
    id uuid primary key default uuidv7(), created_at timestamptz not null, created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    task_id uuid not null references inspection.task(id), assessment_id uuid not null references inspection.assessment(id),
    missed_kind varchar(8) not null check(missed_kind in ('TASK','POINT','ITEM')), missed_key text not null,
    target_kind varchar(8) not null check(target_kind in ('TEAM','PERSON')),
    team_org_id uuid, person_id uuid, points numeric(6,2) not null, period char(7) not null,
    rule_version_id uuid not null, voided boolean not null default false, void_reason varchar(200),
    check((target_kind='TEAM')=(team_org_id is not null) and (target_kind='PERSON')=(person_id is not null)),
    unique(task_id,missed_kind,missed_key,target_kind)
);
create table inspection.penalty_result (
    assessment_id uuid primary key references inspection.assessment(id),
    evaluated_at timestamptz not null, rule_version_id uuid, outcome varchar(32) not null
);
revoke all on inspection.execution,inspection.submission_machine,inspection.record_key,inspection.record,
    inspection.record_default,inspection.assessment,inspection.penalty,inspection.penalty_result from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant execute on function inspection.ensure_record_months() to eam_app;
        grant update(item_total,time_suspect,nfc_abnormal_count) on inspection.task to eam_app;
        revoke all on inspection.execution,inspection.submission_machine,inspection.record_key,inspection.record,
            inspection.record_default,inspection.assessment,inspection.penalty,inspection.penalty_result from eam_app;
        grant select,insert on inspection.execution,inspection.submission_machine,inspection.record_key,
            inspection.record,inspection.assessment,inspection.penalty,inspection.penalty_result to eam_app;
    end if;
end;
$$;
