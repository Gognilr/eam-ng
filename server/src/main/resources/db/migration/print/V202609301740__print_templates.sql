-- WP-1.14：版本化打印模板及不可删除的打印记录。
create table sys.prt_template (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    code varchar(64) not null unique, name varchar(100) not null, doc_type varchar(40) not null,
    paper varchar(20) not null, orientation varchar(10) not null default 'PORTRAIT',
    current_version_id uuid, builtin boolean not null default false, enabled boolean not null default true,
    constraint ck_prt_template_paper check (paper in ('A4','A3','A5','LABEL_60X40','LABEL_100X70')),
    constraint ck_prt_template_orientation check (orientation in ('PORTRAIT','LANDSCAPE'))
);
create table sys.prt_template_version (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    sync_seq bigint not null default nextval('sys.sync_seq'),
    template_id uuid not null references sys.prt_template(id) on delete restrict,
    version_no integer not null, status varchar(16) not null default 'DRAFT',
    html text not null, css text, layout jsonb, sample_model jsonb, published_at timestamptz,
    constraint ux_prt_template_version_no unique (template_id, version_no),
    constraint ck_prt_template_version_status check (status in ('DRAFT','PUBLISHED','RETIRED'))
);
create unique index ux_prt_template_one_draft on sys.prt_template_version(template_id) where status='DRAFT';
create index ix_prt_template_version_sync on sys.prt_template_version(sync_seq);
create trigger tr_prt_template_version_touch_sync_seq before insert or update on sys.prt_template_version
    for each row execute function sys.touch_sync_seq();
alter table sys.prt_template add constraint fk_prt_template_current_version
    foreign key(current_version_id) references sys.prt_template_version(id) on delete restrict deferrable initially deferred;
create table sys.prt_log (
    id uuid primary key default uuidv7(), template_code varchar(64) not null, version_no integer not null,
    doc_type varchar(40) not null, doc_id uuid not null, output varchar(10) not null,
    file_id uuid, copies integer not null default 1, printed_by uuid, printed_at timestamptz not null default now(),
    constraint ck_prt_log_output check(output in ('PDF','PRINT')),
    constraint ck_prt_log_copies check(copies>0)
);
create index ix_prt_log_doc on sys.prt_log(doc_type,doc_id);
