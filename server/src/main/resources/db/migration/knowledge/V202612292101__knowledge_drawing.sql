create table knowledge.drawing (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    drawing_no varchar(80) unique not null, owner_org_id uuid not null, current_version_id uuid
);
revoke all on knowledge.drawing from public, eam_app;
grant select, insert, update on knowledge.drawing to eam_app;
create table knowledge.drawing_version (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    drawing_id uuid not null references knowledge.drawing, owner_org_id uuid not null,
    doc_no text unique not null, version_no varchar(20) not null, status text not null,
    title text not null, category text not null, equipment_id uuid not null, location_id uuid,
    tag text, unit_id uuid, specialty_code text not null, domain_code text not null,
    dwg_file_id uuid not null, pdf_file_id uuid, change_note text not null, effective_at timestamptz,
    operation uuid unique not null, original jsonb not null, unique(drawing_id,version_no)
);
revoke all on knowledge.drawing_version from public, eam_app;
grant select, insert, update on knowledge.drawing_version to eam_app;
create table knowledge.drawing_review (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    subject uuid not null references knowledge.drawing_version, revision int not null, instance_id uuid unique not null,
    rule_id uuid not null, result text, completion_id uuid unique, unique(subject,revision)
);
revoke all on knowledge.drawing_review from public, eam_app;
grant select, insert, update on knowledge.drawing_review to eam_app;
create unique index ux_drawing_current on knowledge.drawing_version(drawing_id) where status='EFFECTIVE';
create unique index ux_drawing_draft on knowledge.drawing_version(drawing_id) where status in ('DRAFT','PENDING_REVIEW');
