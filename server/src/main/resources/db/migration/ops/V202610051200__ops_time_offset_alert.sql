-- WP-1.18 / Q-331：本机时间偏差质量告警周期；不调整业务/系统时钟。
create table sys.ops_time_alert (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    code varchar(32) not null unique,
    active boolean not null default false,
    notified boolean not null default false,
    cycle_id uuid,
    reason varchar(16),
    constraint ck_ops_time_code check (code='LOCAL_APP'),
    constraint ck_ops_time_reason check (reason in ('SKEW','INDETERMINATE','UNAVAILABLE','STALE')),
    constraint ck_ops_time_notification check (not notified or active),
    constraint ck_ops_time_cycle check (
        (active and cycle_id is not null and reason is not null) or
        (not active and cycle_id is null and reason is null)
    )
);
insert into sys.cfg_param(code,module_code,name,value_type,default_value,description) values
('ops.time.warn-skew-seconds','ops','时间偏差告警阈值秒','DECIMAL','1','08第10节 / Q-331；含测量误差分类'),
('ops.time.max-age-seconds','ops','时间偏差采样有效期秒','INTEGER','10','Q-331；只接受当前有效来源，不沿用旧正常值'),
('ops.time.notice','ops','时间偏差监测提醒','JSON','{"title":"时间同步监测告警","body":"时间偏差或测量质量异常，请核对厂内时间来源与监测配置。"}','Q-331；安全站内提醒，不含来源地址或报文');
do $$ begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant select,insert,update on sys.ops_time_alert to eam_app;
        revoke delete on sys.ops_time_alert from eam_app;
    end if;
end $$;
