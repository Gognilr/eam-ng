-- WP-1.18 / Q-338：本机受保护NAS状态消费周期；不访问或更改NAS。
create table sys.ops_nas_alert (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    code varchar(32) not null unique,
    active boolean not null default false,
    notified boolean not null default false,
    cycle_id uuid,
    reason varchar(16),
    constraint ck_ops_nas_code check (code='LOCAL_NAS'),
    constraint ck_ops_nas_reason check (reason in ('CAPACITY_WARNING','UNAVAILABLE','STALE')),
    constraint ck_ops_nas_notification check (not notified or active),
    constraint ck_ops_nas_cycle check (
        (active and cycle_id is not null and reason is not null) or
        (not active and cycle_id is null and reason is null)
    )
);
insert into sys.cfg_param(code,module_code,name,value_type,default_value,description) values
('ops.nas.status-dir','ops','NAS保护状态目录','STRING','nas-status','Q-338；当前机固定盘四主体保护nas-status目录'),
('ops.nas.max-age-min','ops','NAS状态最大年龄分钟','INTEGER','15','Q-338；5..1440，采样与发布时间均检查'),
('ops.nas.monitor-account','ops','NAS监测任务实际账号','STRING','','Q-338；实际Windows SID，缺失拒绝'),
('ops.nas.reader-account','ops','NAS状态读取实际账号','STRING','','Q-338；实际服务低权Windows SID，缺失拒绝'),
('ops.nas.notice','ops','NAS容量状态提醒','JSON','{"title":"NAS容量监测告警","body":"NAS容量超过配置阈值或保护状态不可用，请核对运维监测配置。"}','Q-338；安全站内提醒，不含共享路径或身份');
do $$ begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant select,insert,update on sys.ops_nas_alert to eam_app;
        revoke delete on sys.ops_nas_alert from eam_app;
    end if;
end $$;
