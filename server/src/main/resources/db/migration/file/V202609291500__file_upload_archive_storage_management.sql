-- WP-1.10：文件分片续传、归档任务、缩略图卷和存储管理（P3 3.2–3.6）。
alter table sys.file_blob
    add column thumb_volume_code varchar(32) references sys.file_volume(code) on delete restrict;

alter table sys.file_volume
    add column observed_capacity_bytes bigint;

update sys.file_blob
set thumb_volume_code = volume_code
where thumb_rel_path is not null and thumb_volume_code is null;

alter table sys.file_object
    add constraint ck_file_object_status check (status in ('TEMP', 'ACTIVE', 'EXPIRED'));

create table sys.file_upload (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    file_id uuid not null unique,
    category varchar(20) not null,
    original_name varchar(255) not null,
    total_size bigint not null check (total_size > 0),
    chunk_size integer not null check (chunk_size > 0),
    expected_sha256 char(64) not null,
    volume_code varchar(32) not null references sys.file_volume(code) on delete restrict,
    received integer[] not null default '{}',
    temp_path varchar(500) not null,
    status varchar(12) not null default 'UPLOADING'
        check (status in ('UPLOADING', 'COMPLETE', 'FAILED', 'EXPIRED')),
    expires_at timestamptz not null,
    device_id uuid
);

create index ix_file_upload_expiry on sys.file_upload (status, expires_at);

create table sys.file_archive_job (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    year integer not null,
    categories varchar(20)[] not null,
    target_volume_code varchar(32) not null references sys.file_volume(code) on delete restrict,
    delete_online boolean not null default false,
    status varchar(12) not null default 'PLANNED'
        check (status in ('PLANNED', 'RUNNING', 'VERIFYING', 'DONE', 'FAILED')),
    total_count integer,
    copied_count integer,
    verified_count integer,
    failed_count integer,
    skipped_count integer not null default 0,
    log jsonb
);

create index ix_file_archive_job_pending on sys.file_archive_job (status, created_at);

insert into sys.cfg_param
    (code, module_code, name, value_type, default_value, description)
values
    ('file.av.command', 'file', '病毒扫描命令参数', 'JSON',
        '["MpCmdRun.exe","-Scan","-ScanType","3","-File","{file}","-DisableRemediation"]',
        'P3 3.2，JSON argv；{file} 为单独参数，不经过 shell'),
    ('file.av.timeout-seconds', 'file', '病毒扫描超时秒数', 'INTEGER', '300',
        'P3 3.2，病毒扫描进程最长运行时间')
on conflict (code) do nothing;
