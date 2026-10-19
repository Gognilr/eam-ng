-- WP-1.0：Web 账号登录、失败记录和 Spring Session JDBC 表（P1）。
create table sys.iam_user (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    username varchar(50) not null unique,
    person_id uuid not null unique references sys.org_person(id),
    user_type varchar(16) not null default 'INTERNAL',
    status varchar(16) not null default 'ACTIVE',
    password_hash varchar(200),
    password_changed_at timestamptz,
    must_change_password boolean not null default true,
    failed_count integer not null default 0,
    locked_until timestamptz,
    pin_hash varchar(200),
    pin_failed_count integer not null default 0,
    pin_locked_until timestamptz,
    qr_token_hmac varchar(64),
    qr_token_sha varchar(64),
    qr_issued_at timestamptz,
    card_uid_hmac varchar(64),
    card_uid_sha varchar(64),
    card_bound_at timestamptz,
    restricted_org_id uuid references sys.org_unit(id),
    dingtalk_user_id varchar(64),
    last_login_at timestamptz,
    last_login_ip varchar(45),
    remark varchar(200)
);

create unique index ux_iam_user_qr_hmac
    on sys.iam_user (qr_token_hmac) where qr_token_hmac is not null;
create unique index ux_iam_user_card_hmac
    on sys.iam_user (card_uid_hmac) where card_uid_hmac is not null;

create table sys.iam_password_history (
    id uuid primary key default uuidv7(),
    user_id uuid not null references sys.iam_user(id),
    password_hash varchar(200) not null,
    created_at timestamptz not null default now()
);

create index ix_iam_password_history_user
    on sys.iam_password_history (user_id, created_at desc);

create table sys.iam_login_log (
    id uuid primary key default uuidv7(),
    user_id uuid references sys.iam_user(id),
    username varchar(50),
    login_type varchar(20) not null,
    channel varchar(10) not null,
    device_id uuid,
    ip varchar(45),
    user_agent varchar(300),
    result varchar(30) not null,
    logged_at timestamptz not null default now()
);

create index ix_iam_login_log_user on sys.iam_login_log (user_id, logged_at desc);
create index ix_iam_login_log_time on sys.iam_login_log (logged_at);

create table sys.spring_session (
    primary_id char(36) not null primary key,
    session_id char(36) not null unique,
    creation_time bigint not null,
    last_access_time bigint not null,
    max_inactive_interval integer not null,
    expiry_time bigint not null,
    principal_name varchar(100)
);

create index ix_spring_session_expiry on sys.spring_session (expiry_time);
create index ix_spring_session_principal on sys.spring_session (principal_name);

create table sys.spring_session_attributes (
    session_primary_id char(36) not null references sys.spring_session(primary_id) on delete cascade,
    attribute_name varchar(200) not null,
    attribute_bytes bytea not null,
    primary key (session_primary_id, attribute_name)
);
