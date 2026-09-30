-- WP-1.15：移动终端、设备证书、CA 与短期 App 令牌（P1 3.4）。
alter table sys.iam_user add column card_uid_salt varchar(32);

create table sys.iam_device (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    device_no varchar(40) not null unique,
    name varchar(100) not null,
    device_kind varchar(16) not null,
    mode varchar(16) not null,
    owner_org_id uuid references sys.org_unit(id),
    owner_user_id uuid references sys.iam_user(id),
    model varchar(100),
    android_version varchar(20),
    app_version varchar(20),
    nfc_supported boolean not null default false,
    status varchar(20) not null default 'PENDING_ENROLL',
    enroll_code_hmac varchar(64),
    enroll_expires_at timestamptz,
    enrolled_at timestamptz,
    last_seen_at timestamptz,
    last_sync_at timestamptz,
    last_ip varchar(45),
    wipe_requested_at timestamptz,
    wiped_at timestamptz,
    remark varchar(200),
    constraint ck_iam_device_kind check (device_kind in ('EX_PAD', 'EX_PHONE', 'PHONE')),
    constraint ck_iam_device_mode check (mode in ('SHARED', 'PERSONAL')),
    constraint ck_iam_device_status check (
        status in ('PENDING_ENROLL', 'ACTIVE', 'DISABLED', 'WIPE_PENDING', 'WIPED')
    ),
    constraint ck_iam_device_owner check (
        (mode = 'SHARED' and owner_org_id is not null)
        or (mode = 'PERSONAL' and owner_user_id is not null)
    ),
    constraint ck_iam_phone_personal check (device_kind <> 'PHONE' or mode = 'PERSONAL')
);

create index ix_iam_device_owner_org on sys.iam_device (owner_org_id);
create index ix_iam_device_owner_user on sys.iam_device (owner_user_id);
create index ix_iam_device_status on sys.iam_device (status);
create unique index ux_iam_device_enroll_hmac
    on sys.iam_device (enroll_code_hmac) where enroll_code_hmac is not null;

create table sys.iam_device_cert (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    device_id uuid not null references sys.iam_device(id),
    serial_no varchar(64) not null unique,
    fingerprint varchar(64) not null unique,
    subject varchar(200) not null,
    not_before timestamptz not null,
    not_after timestamptz not null,
    status varchar(16) not null default 'VALID',
    revoked_at timestamptz,
    revoke_reason varchar(100),
    constraint ck_iam_device_cert_status check (
        status in ('VALID', 'SUPERSEDED', 'REVOKED', 'EXPIRED')
    ),
    constraint ck_iam_device_cert_dates check (not_after > not_before)
);

create index ix_iam_device_cert_device on sys.iam_device_cert (device_id);
create index ix_iam_device_cert_expiry on sys.iam_device_cert (not_after);
create index ix_iam_device_cert_valid on sys.iam_device_cert (fingerprint, not_after)
    where status = 'VALID';

create table sys.iam_ca (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    name varchar(100) not null,
    cert_pem text not null,
    chain_pem text not null,
    key_enc text not null,
    not_after timestamptz not null,
    status varchar(16) not null default 'ACTIVE',
    constraint ck_iam_ca_status check (status in ('ACTIVE', 'RETIRED'))
);

create unique index ux_iam_ca_active on sys.iam_ca ((status)) where status = 'ACTIVE';
create index ix_iam_ca_expiry on sys.iam_ca (not_after);

create table sys.iam_app_token (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    token_type varchar(10) not null,
    token_hash varchar(64) not null unique,
    user_id uuid not null references sys.iam_user(id),
    device_id uuid not null references sys.iam_device(id),
    login_type varchar(20) not null,
    expires_at timestamptz not null,
    last_used_at timestamptz,
    revoked_at timestamptz,
    revoke_reason varchar(50),
    constraint ck_iam_app_token_type check (token_type in ('ACCESS', 'REFRESH'))
);

create index ix_iam_app_token_user on sys.iam_app_token (user_id);
create index ix_iam_app_token_device on sys.iam_app_token (device_id);
create index ix_iam_app_token_expiry on sys.iam_app_token (expires_at);
