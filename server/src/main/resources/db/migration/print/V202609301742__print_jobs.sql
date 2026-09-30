-- Q-195：私有批量 PDF 的技术任务元数据；不删除打印记录。
create table sys.prt_job (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),created_by uuid not null,
    updated_at timestamptz,updated_by uuid,version integer not null default 0,
    template_code varchar(64) not null references sys.prt_template(code) on delete restrict,
    doc_ids jsonb not null,status varchar(16) not null,file_id uuid,finished_at timestamptz,
    constraint ck_prt_job_status check(status in ('RUNNING','DONE','FAILED')),
    constraint ck_prt_job_docs check(jsonb_typeof(doc_ids)='array')
);
create index ix_prt_job_creator on sys.prt_job(created_by,created_at desc);
