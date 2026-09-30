create table sys.ops_backup_run (
    id uuid primary key default uuidv7(),created_at timestamptz not null default now(),created_by uuid,
    updated_at timestamptz,updated_by uuid,version integer not null default 0,
    kind varchar(16) not null,started_at timestamptz not null,finished_at timestamptz,status varchar(10) not null,
    size_bytes bigint,target varchar(300),message varchar(1000),source_file varchar(300) not null unique,
    constraint ck_ops_backup_kind check(kind in ('DB_FULL','DB_INCR','WAL_ARCHIVE','FILES','RESTORE_TEST')),
    constraint ck_ops_backup_status check(status in ('OK','FAILED')),
    constraint ck_ops_backup_size check(size_bytes>=0)
);
create index ix_ops_backup_finished on sys.ops_backup_run(finished_at desc);
create table sys.ops_backup_alert (
    id uuid primary key default uuidv7(),created_at timestamptz not null default now(),created_by uuid,
    updated_at timestamptz,updated_by uuid,version integer not null default 0,
    code varchar(40) not null unique,active boolean not null default false,notified boolean not null default false,cycle_id uuid
);
insert into sys.cfg_param(code,module_code,name,value_type,default_value,description)
values ('ops.backup.status-dir','ops','备份状态目录','STRING','backup/status','P4 7；由部署配置专用状态目录，不自动更改系统设置'),
       ('ops.backup.max-age-min','ops','数据库成功备份最长间隔（分钟）','INTEGER','1560','P4 7；超过该时限告警'),
       ('ops.backup.notice','ops','备份告警站内提醒','JSON','{"title":"数据库备份告警","body":"数据库备份超过配置时限，请查看运维控制台。"}','P4 7；只发安全固定配置文本，不包含状态原文或目录');
