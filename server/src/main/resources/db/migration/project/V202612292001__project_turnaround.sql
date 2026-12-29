create table project.turnaround (
    id uuid primary key references project.revision(id),
    project_id uuid not null references project.project(id),
    version int not null, created_at timestamptz not null, created_by uuid,
    payload jsonb not null, unique(project_id,version),
    foreign key(project_id,version) references project.revision(doc_id,version)
);
create table project.handover (
    id uuid primary key default uuidv7(), project_id uuid not null, subitem_id uuid not null,
    order_id uuid not null unique, completion_id uuid not null unique, version int not null,
    created_at timestamptz not null, created_by uuid not null,
    unique(project_id,subitem_id),
    foreign key(project_id,version) references project.turnaround(project_id,version),
    foreign key(project_id,subitem_id) references project.assignment(project_id,subitem_id)
);
create table project.pssr_template (
    id uuid primary key default uuidv7(), type_code varchar(40) not null, location_id uuid,
    version int not null, entries jsonb not null, created_at timestamptz not null, created_by uuid,
    unique nulls not distinct(type_code,location_id,version)
);
create table project.dispatch_notice (
    id uuid primary key default uuidv7(), project_id uuid not null references project.project(id),
    topic text not null, business_day date not null, created_at timestamptz not null,
    unique(project_id,topic,business_day)
);
alter table project.assignment add column released_at timestamptz;
alter table project.assignment drop constraint assignment_backlog_id_key;
create unique index ux_assignment_active_backlog on project.assignment(backlog_id)
    where released_at is null;
grant select,insert on project.turnaround,project.handover,project.pssr_template,project.dispatch_notice to eam_app;

create table project.review_signature (
    id uuid primary key, project_id uuid not null references project.project(id), version int not null,
    purpose text not null, content jsonb not null, created_by uuid not null, created_at timestamptz not null,
    unique(project_id,version,purpose)
);
grant select,insert on project.review_signature to eam_app;
