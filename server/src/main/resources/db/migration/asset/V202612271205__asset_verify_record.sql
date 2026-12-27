-- WP-2.5，Q-691。核对原件与现场提议不可改写，审批结果仍由原主档流程持有。
create table asset.verify_record (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null,
    created_by uuid not null,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    op_id uuid not null,
    equipment_id uuid references asset.equipment(id) on delete restrict,
    equipment_version integer,
    location_id uuid references asset.location(id) on delete restrict,
    location_version integer,
    installation_id uuid references asset.install_hist(id) on delete restrict,
    result varchar(12) not null check(result in ('MATCH','MISMATCH','NOT_FOUND','EXTRA')),
    original jsonb not null check(jsonb_typeof(original)='object'),
    proposed_changes jsonb check(jsonb_typeof(proposed_changes)='object'),
    verifier_id uuid not null check(verifier_id=created_by),
    verified_at timestamptz not null,
    status varchar(10) not null default 'PENDING'
        check(status in ('PENDING','CONFIRMED','REJECTED','REFERRED','APPLIED')),
    reviewed_by uuid check(reviewed_by<>verifier_id),
    reviewed_at timestamptz,
    review_comment varchar(300),
    review_id uuid unique references asset.equipment_application(review_id) on delete restrict,
    applied_version integer,
    constraint ux_verify_record_operation unique(verifier_id,op_id),
    constraint ck_verify_record_target check (
        (equipment_id is null)=(equipment_version is null)
        and (location_id is null)=(location_version is null)
        and (installation_id is not null)=(equipment_id is not null and location_id is not null)
        and (result='EXTRA')=(equipment_id is null)
        and (location_id is not null or equipment_id is not null)
        and (result not in ('MATCH','NOT_FOUND') or proposed_changes is null)
        and (result<>'MISMATCH' or proposed_changes is not null)),
    constraint ck_verify_record_review check (
        (status='PENDING')=(reviewed_by is null)
        and (status='PENDING')=(reviewed_at is null)
        and (status<>'REJECTED' or nullif(btrim(review_comment),'') is not null)
        and (status<>'REFERRED' or review_id is not null)
        and (review_id is null or status in ('REFERRED','APPLIED'))
        and (status not in ('APPLIED','REFERRED') or result='MISMATCH')
        and (status='APPLIED')=(applied_version is not null)
        and (applied_version is null or applied_version=equipment_version+1))
);
create index ix_verify_record_status on asset.verify_record(status,verified_at);
create index ix_verify_record_equipment on asset.verify_record(equipment_id);
create index ix_verify_record_location on asset.verify_record(location_id);
create index ix_verify_record_installation on asset.verify_record(installation_id);
revoke all on asset.verify_record from public,eam_app;
grant select,insert,update(status,reviewed_by,reviewed_at,review_comment,review_id,
    applied_version,updated_at,updated_by,version) on asset.verify_record to eam_app;
