-- WP-1.18 / Q-387：可信跨机监测当前告警周期；完整历史通过审计保留。
create table sys.ops_remote_host_alert (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    code varchar(16) not null unique,
    active boolean not null default false,
    notified boolean not null default false,
    cycle_id uuid,
    reason varchar(32),
    constraint ck_ops_remote_host_code check (code in ('BACKUP','DMZ')),
    constraint ck_ops_remote_host_reason check (reason in ('UNAVAILABLE','STALE','TIME_UNAVAILABLE','TIME_SKEW','TIME_UNCERTAIN','DISK_UNAVAILABLE','DISK_CAPACITY')),
    constraint ck_ops_remote_host_notification check (not notified or active),
    constraint ck_ops_remote_host_cycle check (
        (active and cycle_id is not null and reason is not null) or
        (not active and cycle_id is null and reason is null)
    )
);
insert into sys.cfg_param(code,module_code,name,value_type,default_value,description) values
('ops.host.max-age-seconds','ops','跨机主机状态有效期秒','INTEGER','900','Q-382；1..86400，整份发布及磁盘时刻；与本机采样年龄分别判断'),
('ops.host.disk.warn-percent','ops','跨机主机磁盘告警比例','INTEGER','80','08第7节 / Q-382；1..100，整数容量严格超过，端点不由此配置'),
('ops.host.notice','ops','独立主机监测提醒','JSON','{"title":"独立主机监测告警","body":"独立主机时间、磁盘或可信监测来源异常，请查看运维控制台。"}','Q-387；安全站内提醒，不含路径、身份、证书或响应正文')
on conflict(code) do nothing;
do $$ begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant select,insert,update on sys.ops_remote_host_alert to eam_app;
        revoke delete on sys.ops_remote_host_alert from eam_app;
    end if;
end $$;
