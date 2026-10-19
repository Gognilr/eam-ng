create table sys.ops_health_alert (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    code varchar(40) not null unique check (code='LOCAL_HEALTH'),
    active boolean not null default false,
    notified boolean not null default false,
    cycle_id uuid,
    constraint ck_ops_health_notification check (not notified or active)
);
insert into sys.cfg_param(code,module_code,name,value_type,default_value,description) values
('ops.health.status-dir','ops','健康任务状态目录','STRING','health-status','Q-284；严格四主体ACL的本机健康状态目录'),
('ops.health.max-age-min','ops','健康状态最大年龄分钟','INTEGER','15','Q-284；范围5–1440，过期显示STALE'),
('ops.health.monitor-account','ops','健康任务实际账号','STRING','','Q-284；信息中心预建健康任务账号，缺失拒绝可信读取'),
('ops.health.reader-account','ops','健康读取服务实际账号','STRING','','Q-284；EAM实际低权服务账号，缺失拒绝可信读取'),
('ops.health.notice','ops','健康告警站内提醒','JSON','{"title":"系统健康告警","body":"健康任务异常或状态不可用，请查看运维控制台。"}','Q-284；不含路径、身份或状态原文的安全站内文本');
update sys.cfg_param set min_value='5',max_value='1440' where code='ops.health.max-age-min';
do $$ begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant select,insert,update on sys.ops_health_alert to eam_app;
        revoke delete on sys.ops_health_alert from eam_app;
    end if;
end $$;