alter table sys.lc_doc_type
    add column attachment_category_codes varchar(64)[];

create table sys.lc_doc_link (
    id uuid primary key default uuidv7(),
    from_type varchar(40) not null,
    from_id uuid not null,
    from_no varchar(40),
    to_type varchar(40) not null,
    to_id uuid not null,
    to_no varchar(40),
    link_type varchar(16) not null check (link_type in ('SOURCE', 'RELATED', 'PARENT', 'FOLLOW_UP')),
    created_at timestamptz not null,
    created_by uuid
);

create unique index ux_lc_doc_link_active
    on sys.lc_doc_link (from_type, from_id, to_type, to_id, link_type);

create index ix_lc_doc_link_to
    on sys.lc_doc_link (to_type, to_id);

create table sys.lc_doc_link_removed (
    id uuid primary key,
    from_type varchar(40) not null,
    from_id uuid not null,
    from_no varchar(40),
    to_type varchar(40) not null,
    to_id uuid not null,
    to_no varchar(40),
    link_type varchar(16) not null check (link_type in ('SOURCE', 'RELATED', 'PARENT', 'FOLLOW_UP')),
    created_at timestamptz not null,
    created_by uuid,
    removed_at timestamptz not null,
    removed_by uuid not null,
    reason text not null
);

create index ix_lc_doc_link_removed_from
    on sys.lc_doc_link_removed (from_type, from_id, removed_at);

create index ix_lc_doc_link_removed_to
    on sys.lc_doc_link_removed (to_type, to_id, removed_at);