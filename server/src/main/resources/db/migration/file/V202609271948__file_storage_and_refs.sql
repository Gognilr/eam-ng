-- WP-1.0：本地文件卷、内容、文件对象和单据绑定（P3）。
create table sys.file_volume (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    code varchar(32) not null unique,
    name varchar(100) not null,
    root_path varchar(500) not null,
    kind varchar(10) not null,
    status varchar(10) not null default 'ONLINE',
    capacity_bytes bigint,
    warn_percent integer not null default 80,
    used_bytes bigint,
    free_bytes bigint,
    last_check_at timestamptz,
    description varchar(300)
);

create table sys.file_category_rule (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    category varchar(20) not null unique,
    volume_code varchar(32) not null references sys.file_volume(code),
    path_pattern varchar(200) not null,
    max_size_mb integer not null,
    allowed_types varchar(100)[] not null,
    thumbnail boolean not null default false,
    encrypt boolean not null default false,
    image_max_edge integer,
    retention jsonb
);

create table sys.file_blob (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    sha256 char(64) not null unique,
    size_bytes bigint not null,
    mime_type varchar(100) not null,
    volume_code varchar(32) not null references sys.file_volume(code),
    rel_path varchar(500) not null,
    thumb_rel_path varchar(500),
    width integer,
    height integer,
    encrypted boolean not null default false,
    status varchar(12) not null default 'ACTIVE',
    archived_at timestamptz,
    online_copy_removed boolean not null default false
);

create index ix_file_blob_status on sys.file_blob (status, created_at);

create table sys.file_object (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    sync_seq bigint,
    blob_id uuid not null references sys.file_blob(id),
    category varchar(20) not null,
    original_name varchar(255) not null,
    ext varchar(16),
    taken_at timestamptz,
    watermark jsonb,
    uploader_id uuid,
    device_id uuid,
    status varchar(10) not null default 'TEMP'
);

create index ix_file_object_blob on sys.file_object (blob_id);
create index ix_file_object_status on sys.file_object (status, created_at);

create table sys.file_ref (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    file_id uuid not null references sys.file_object(id),
    doc_type varchar(40) not null,
    doc_id uuid not null,
    category varchar(32) not null,
    sort integer not null default 0,
    removed boolean not null default false
);

create index ix_file_ref_doc on sys.file_ref (doc_type, doc_id);
create index ix_file_ref_file on sys.file_ref (file_id);
