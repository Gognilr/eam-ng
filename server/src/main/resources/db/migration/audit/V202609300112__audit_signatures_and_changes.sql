-- WP-1.12：字段历史、签名策略和不可删除的电子签名证据。
create table sys.aud_change_log (
    id uuid primary key default uuidv7(), entity_type varchar(64) not null, entity_id uuid not null,
    diff jsonb not null, source varchar(10) not null check (source in ('WEB','APP','IMPORT','SYSTEM','SYNC')),
    reason varchar(300), changed_by uuid, changed_at timestamptz not null default now()
);
create index ix_aud_change_object on sys.aud_change_log(entity_type,entity_id,changed_at desc);
create table sys.aud_signature_policy (
    id uuid primary key default uuidv7(), created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    purpose varchar(32) not null, doc_type varchar(40),
    level varchar(12) not null check (level in ('SESSION','REAUTH','REAUTH_INK')),
    allow_sample boolean not null default true, statement varchar(200), remark varchar(200),
    unique nulls not distinct (purpose,doc_type)
);
create table sys.aud_signature (
    id uuid primary key default uuidv7(), signer_kind varchar(12) not null check (signer_kind in ('USER','FIELD_PERSON')),
    signer_user_id uuid, signer_field_person_id uuid, signer_name varchar(50) not null,
    auth_method varchar(16) not null check (auth_method in ('PASSWORD','PIN','QR_PIN','CARD_PIN','PASS_QR')),
    image_file_id uuid, ink_data_file_id uuid, ink_sha256 char(64), ink_source varchar(8) check (ink_source in ('LIVE','SAMPLE')),
    level varchar(12) not null check (level in ('REAUTH','REAUTH_INK','FIELD_INK')),
    witness_user_id uuid, doc_type varchar(40) not null, doc_id uuid not null, purpose varchar(32) not null,
    statement varchar(200), content_hash char(64) not null, signed_at timestamptz not null,
    received_at timestamptz not null default now(), device_id uuid,
    check ((signer_kind = 'USER' and signer_user_id is not null and signer_field_person_id is null and witness_user_id is null and level <> 'FIELD_INK') or
           (signer_kind = 'FIELD_PERSON' and signer_user_id is null and signer_field_person_id is not null and witness_user_id is not null and level = 'FIELD_INK' and auth_method = 'PASS_QR' and ink_source = 'LIVE')),
    check (level = 'REAUTH' or image_file_id is not null),
    check (ink_source is distinct from 'LIVE' or (ink_data_file_id is not null and ink_sha256 is not null))
);
create index ix_aud_signature_object on sys.aud_signature(doc_type,doc_id);
revoke all on sys.aud_signature,sys.aud_change_log from public;
do $$ begin
    if exists (select 1 from pg_roles where rolname = 'eam_app') then
        revoke all on sys.aud_signature,sys.aud_change_log from eam_app;
        grant select,insert on sys.aud_signature,sys.aud_change_log to eam_app;
    end if;
end $$;
