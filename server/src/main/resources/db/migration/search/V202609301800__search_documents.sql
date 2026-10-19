-- WP-1.14：HanLP + PostgreSQL simple 全文索引；来源快照失效停用，不删除业务数据。
create table sys.srch_doc (
    id uuid primary key default uuidv7(),created_at timestamptz not null default now(),created_by uuid,
    updated_at timestamptz,updated_by uuid,version integer not null default 0,
    doc_type varchar(40) not null,doc_id uuid not null,title varchar(300) not null,tokens tsvector not null,
    snippet text,owner_org_id uuid,specialty_code varchar(32),domain_code varchar(32),
    visibility varchar(16) not null default 'SCOPED',source_updated_at timestamptz not null,enabled boolean not null default true,
    constraint ux_srch_doc_object unique(doc_type,doc_id),
    constraint ck_srch_doc_visibility check(visibility in ('PUBLIC','SCOPED'))
);
create index ix_srch_doc_tokens on sys.srch_doc using gin(tokens);
