create table sys.ops_storage_alert (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    code varchar(40) not null unique,
    active boolean not null default false,
    notified boolean not null default false,
    cycle_id uuid,
    reason varchar(16),
    constraint ck_ops_storage_code check (code='SOURCE' or (left(code,7)='VOLUME:' and length(code) between 8 and 39)),
    constraint ck_ops_storage_reason check (reason in ('CAPACITY','UNAVAILABLE')),
    constraint ck_ops_storage_notification check (not notified or active),
    constraint ck_ops_storage_cycle check (
        (active and cycle_id is not null and reason is not null) or
        (not active and cycle_id is null and reason is null)
    )
);
insert into sys.cfg_param(code,module_code,name,value_type,default_value,description) values
('ops.storage.notice','ops','存储容量监测提醒','JSON','{"title":"存储容量告警","body":"存储卷容量超过配置阈值或采样不可用，请查看运维控制台并核对存储配置。"}','Q-326；安全站内提醒，不含卷目录或异常正文');
do $$ begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant select,insert,update on sys.ops_storage_alert to eam_app;
        revoke delete on sys.ops_storage_alert from eam_app;
    end if;
end $$;
