create schema if not exists hazard;
create table hazard.hazard (
    id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid not null,
    updated_at timestamptz,updated_by uuid,version integer not null default 0,sync_seq bigint not null,
    doc_no varchar(40) unique not null,status varchar(32) not null,source varchar(20) not null,
    owner_org_id uuid not null, equipment_id uuid,location_id uuid,reporter_id uuid not null,
    found_at timestamptz not null,description varchar(2000) not null,photo_ids uuid[] not null,
    category_code varchar(40),suggested_level varchar(16),source_branch uuid unique,
    anomaly_id uuid,occurrence_id uuid unique,verifier_ids uuid[] not null,rule_version uuid,urgent_rule_version uuid,
    level_code varchar(16),resp_org_id uuid,resp_person_id uuid,due_at timestamptz,
    measures varchar(1000),temporary boolean,reason varchar(500), duplicate_of uuid references hazard.hazard,
    check(equipment_id is not null or location_id is not null),
    check((source_branch is null)=(occurrence_id is null)),
    check(status in ('DRAFT','PENDING_VERIFY','NOT_HAZARD','DUPLICATE','PENDING_RECTIFY','PENDING_MAJOR_CONFIRM'))
);
create index ix_hazard_owner on hazard.hazard(owner_org_id,status,created_at);
create index ix_hazard_reporter on hazard.hazard(reporter_id,created_at);
create trigger tr_hazard_seq before insert or update on hazard.hazard for each row execute function sys.touch_sync_seq();
create table hazard.intake_action (
    id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid not null,
    updated_at timestamptz,updated_by uuid,version integer not null default 0,device_id uuid,
    hazard_id uuid not null references hazard.hazard,action varchar(32) not null,op_id uuid unique not null,
    binding varchar(64) not null,stage varchar(32) not null,doc_version integer not null,unique(hazard_id,doc_version)
);
revoke all on hazard.hazard,hazard.intake_action from public;
do $$ begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant usage on schema hazard to eam_app;
        grant select,insert,update on hazard.hazard to eam_app;
        grant select,insert on hazard.intake_action to eam_app;
    end if;
end $$;
