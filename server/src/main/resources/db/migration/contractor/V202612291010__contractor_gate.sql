create table contractor.access_group (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid,
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid,
    version integer not null default 0,
    location_id uuid unique not null, owner_org_id uuid not null, location_name text not null,
    group_code varchar(64) not null unique, key_area boolean not null, enabled boolean not null
);
revoke all on contractor.access_group from public, eam_app;
grant select, insert, update on contractor.access_group to eam_app;

create table contractor.camera (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid,
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid,
    version integer not null default 0,
    location_id uuid unique not null, owner_org_id uuid not null, channel varchar(64) unique not null, enabled boolean not null
);
revoke all on contractor.camera from public, eam_app;
grant select, insert, update on contractor.camera to eam_app;

create table contractor.entry_permit (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid,
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid,
    version integer not null default 0,
    doc_no varchar(40) unique not null, owner_org_id uuid not null, specialty_code varchar(64) not null,
    status varchar(24) not null, closed_at timestamptz, company_id uuid not null references contractor.company, parent_id uuid references contractor.entry_permit,
    entry_type varchar(20) not null, purpose text not null, valid_from date not null, valid_to date not null,
    original jsonb not null, requirements jsonb, leader_required boolean not null, extension date,
    check(valid_to>=valid_from)
);
revoke all on contractor.entry_permit from public, eam_app;
grant select, insert, update on contractor.entry_permit to eam_app;

create table contractor.entry_review (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid,
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid,
    version integer not null default 0,
    doc_type varchar(32) not null, doc_id uuid not null, stage varchar(24) not null, rule_id uuid not null,
    facts jsonb not null, instance_id uuid unique not null, result varchar(16), completion_id uuid unique
);
revoke all on contractor.entry_review from public, eam_app;
grant select, insert, update on contractor.entry_review to eam_app;

create table contractor.pass (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid,
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid,
    version integer not null default 0,
    entry_id uuid not null references contractor.entry_permit, person_id uuid not null references contractor.ext_person,
    token uuid unique not null default gen_random_uuid(), status varchar(12) not null,
    valid_from date not null, valid_to date not null, reason text, unique(entry_id,person_id)
);
revoke all on contractor.pass from public, eam_app;
grant select, insert, update on contractor.pass to eam_app;

create table contractor.access_grant (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid,
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid,
    version integer not null default 0,
    pass_id uuid not null references contractor.pass, location_id uuid not null, group_code varchar(64) not null,
    person_id uuid not null references contractor.ext_person, desired boolean not null, valid_to date not null,
    state varchar(24) not null, outbox_id uuid, receipt_at timestamptz, unique(pass_id,location_id)
);
revoke all on contractor.access_grant from public, eam_app;
grant select, insert, update on contractor.access_grant to eam_app;

create table contractor.access_receipt (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid,
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid,
    version integer not null default 0,
    source varchar(12) not null, event_key varchar(100) not null, fingerprint text not null, unique(source,event_key)
);
revoke all on contractor.access_receipt from public, eam_app;
grant select, insert, update on contractor.access_receipt to eam_app;

create table contractor.presence (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid,
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid,
    version integer not null default 0,
    person_id uuid unique not null references contractor.ext_person, pass_id uuid not null references contractor.pass,
    location_id uuid not null, inside boolean not null, event_at timestamptz not null, receipt_id uuid not null
);
revoke all on contractor.presence from public, eam_app;
grant select, insert, update on contractor.presence to eam_app;

create table contractor.material_pass (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid,
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid,
    version integer not null default 0,
    doc_no varchar(40) unique not null, owner_org_id uuid not null, specialty_code varchar(64) not null,
    status varchar(24) not null, closed_at timestamptz, token uuid unique not null default gen_random_uuid(), nature varchar(12) not null, sub_kind varchar(24) not null,
    company_id uuid, company_name text not null, reason text not null, entry_id uuid references contractor.entry_permit,
    needs_return boolean not null default false, expected_back date, total_value numeric(16,2),
    wo_id uuid, wo_no text, action_id uuid unique, installation_id uuid, equipment_id uuid, photo_id uuid,
    accessories text, check(nature in ('EXTERNAL','PLANT_OUT')),check(not needs_return or expected_back is not null)
);
revoke all on contractor.material_pass from public, eam_app;
grant select, insert, update on contractor.material_pass to eam_app;

create table contractor.material_line (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid,
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid,
    version integer not null default 0,
    pass_id uuid not null references contractor.material_pass, name text not null, unit text not null,
    serial_no text, qty_planned numeric(14,4) not null check(qty_planned>0),
    qty_in numeric(14,4) not null default 0 check(qty_in between 0 and qty_planned),
    qty_out numeric(14,4) not null default 0 check(qty_out between 0 and qty_planned),
    qty_returned numeric(14,4) not null default 0 check(qty_returned between 0 and qty_out),
    unique(pass_id,serial_no),check(serial_no is null or qty_planned=1)
);
revoke all on contractor.material_line from public, eam_app;
grant select, insert, update on contractor.material_line to eam_app;

create table contractor.material_move (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid,
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid,
    version integer not null default 0,
    pass_id uuid not null references contractor.material_pass, operation_id uuid unique not null,
    direction varchar(8) not null, moved_at timestamptz not null, lines jsonb not null, anomaly text, photo bytea,
    device_id uuid,check(anomaly is null or photo is not null)
);
revoke all on contractor.material_move from public, eam_app;
grant select, insert, update on contractor.material_move to eam_app;

create table contractor.gate_operation (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid,
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid,
    version integer not null default 0,
    operation_id uuid unique not null, device_id uuid, fingerprint text not null, target_id uuid, outcome text
);
revoke all on contractor.gate_operation from public, eam_app;
grant select, insert, update on contractor.gate_operation to eam_app;

create table contractor.gate_alert (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid,
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid,
    version integer not null default 0,
    topic text not null,target_id uuid not null,recipient_id uuid not null, unique(topic,target_id,recipient_id)
);
revoke all on contractor.gate_alert from public, eam_app;
grant select, insert, update on contractor.gate_alert to eam_app;

create table contractor.access_diff (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid,
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid,
    version integer not null default 0,
    group_code text not null,person_id uuid not null,expected date,actual date,resolved_at timestamptz
);
revoke all on contractor.access_diff from public, eam_app;
grant select, insert, update on contractor.access_diff to eam_app;

create table contractor.access_file (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default current_timestamp,
    created_by uuid,
    updated_at timestamptz not null default current_timestamp,
    updated_by uuid,
    version integer not null default 0,
    run_on date not null unique, changes jsonb not null
);
revoke all on contractor.access_file from public, eam_app;
grant select, insert, update on contractor.access_file to eam_app;

create table contractor.access_event (
    id uuid not null references contractor.access_receipt, event_at timestamptz not null,
    person_id uuid not null, pass_id uuid not null references contractor.pass, location_id uuid not null,
    direction varchar(3) not null check(direction in ('IN','OUT')), gate_point text not null,
    received_at timestamptz not null, recorded_by uuid, primary key (id,event_at)
) partition by range(event_at);
create table contractor.access_event_default partition of contractor.access_event default;
revoke all on contractor.access_event, contractor.access_event_default from public, eam_app;
grant select, insert on contractor.access_event to eam_app;
create index ix_access_event_person on contractor.access_event(person_id,event_at desc);
create index ix_pass_person on contractor.pass(person_id,status);
create index ix_entry_company on contractor.entry_permit(company_id,status);
create unique index ux_gate_review on contractor.entry_review(doc_id) where result is null;
create index ix_grant_person on contractor.access_grant(person_id,group_code);
create index ix_move_pass on contractor.material_move(pass_id);
create unique index ux_active_repair on contractor.material_pass(equipment_id)
    where equipment_id is not null and status not in ('CLOSED','CANCELLED','REJECTED');
insert into sys.cfg_param(code,module_code,name,value_type,default_value,description) values
('contractor.entry-leader-days','contractor','入厂加签天数上限','INTEGER','7','超过此天数需分管领导加签，09 第 15 节')
on conflict(code) do nothing;
