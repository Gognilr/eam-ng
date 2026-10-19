-- WP-1.18 / Q-328：保留每日证书告警周期，默认预警策略仅由参数提供。
create table sys.ops_certificate_alert (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    code varchar(32) not null unique,
    active boolean not null default false,
    notified boolean not null default false,
    cycle_id uuid,
    reason varchar(16),
    constraint ck_ops_certificate_code check (code in ('APP_HTTPS','INTERNAL_PROXY','DMZ_PROXY','INTERMEDIATE_CA')),
    constraint ck_ops_certificate_reason check (reason in ('EXPIRY','UNAVAILABLE')),
    constraint ck_ops_certificate_notification check (not notified or active),
    constraint ck_ops_certificate_cycle check (
        (active and cycle_id is not null and reason is not null) or
        (not active and cycle_id is null and reason is null)
    )
);
insert into sys.cfg_param(code,module_code,name,value_type,default_value,description) values
('ops.certificate.warn-before-days','ops','证书提前预警天数','INTEGER','60','08第7节 / Q-328；所有服务器和中间CA每日检查'),
('ops.certificate.notice','ops','证书到期监测提醒','JSON','{"title":"证书有效期告警","body":"服务器证书或中间证书临近到期或采样不可用，请核对运维监测和证书配置。"}','Q-328；安全站内提醒，不含路径或证书材料');
do $$ begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant select,insert,update on sys.ops_certificate_alert to eam_app;
        revoke delete on sys.ops_certificate_alert from eam_app;
    end if;
end $$;
