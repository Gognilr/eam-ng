-- WP-1.14：导入任务与错误记录；Q-189 私有归属与分批提交。
create table sys.imp_job (
    id uuid primary key default uuidv7(), created_at timestamptz not null default now(), created_by uuid not null,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    def_code varchar(40) not null, params jsonb not null default '{}', source_file_id uuid not null,
    status varchar(16) not null check (status in ('UPLOADED','VALIDATING','VALIDATED','IMPORTING','DONE','FAILED','CANCELLED')),
    total_rows integer not null default 0, error_rows integer not null default 0,
    created_rows integer not null default 0, updated_rows integer not null default 0, failed_rows integer not null default 0,
    error_file_id uuid, result_file_id uuid, started_at timestamptz, finished_at timestamptz,
    preview jsonb not null default '[]', row_file_ids jsonb not null default '{}'
);
create index ix_imp_job_creator on sys.imp_job(created_by,created_at desc);
create table sys.imp_error (
    id uuid primary key default uuidv7(), job_id uuid not null references sys.imp_job(id),
    sheet_name varchar(50), row_no integer not null, column_key varchar(64), message varchar(300) not null
);
create index ix_imp_error_job_row on sys.imp_error(job_id,row_no);
