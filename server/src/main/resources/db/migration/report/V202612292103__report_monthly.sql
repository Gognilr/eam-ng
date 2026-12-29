create table report.period_lock (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    month date not null,owner_org_id uuid not null,specialty_code text not null,domain_code text not null,
    unique(month,owner_org_id,specialty_code,domain_code)
);
revoke all on report.period_lock from public, eam_app;
grant select, insert, update on report.period_lock to eam_app;
create table report.kpi_target (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    year integer not null,code text not null,direction text not null,target numeric,
    dimension text not null default '',unique(year,code,dimension,version)
);
revoke all on report.kpi_target from public, eam_app;
grant select, insert, update on report.kpi_target to eam_app;
create table report.monthly_report (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    doc_no text not null, kind text not null, month date not null, owner_org_id uuid not null,
    specialty_code text not null, domain_code text not null,status text not null,
    unique(kind,month,owner_org_id,specialty_code,domain_code)
);
revoke all on report.monthly_report from public, eam_app;
grant select, insert, update on report.monthly_report to eam_app;
create table report.monthly_revision (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    report_id uuid not null references report.monthly_report, payload jsonb not null, digest text not null,
    unique(report_id,version)
);
revoke all on report.monthly_revision from public, eam_app;
grant select, insert, update on report.monthly_revision to eam_app;
create table report.review (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    report_id uuid not null references report.monthly_report,revision integer not null,
    rule_id uuid not null, instance_id uuid unique not null, result text, completion_id uuid unique,
    unique(report_id,revision),foreign key(report_id,revision) references report.monthly_revision(report_id,version)
);
revoke all on report.review from public, eam_app;
grant select, insert, update on report.review to eam_app;
create table report.archive (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    report_id uuid unique not null references report.monthly_report,revision integer not null,
    pdf bytea not null,word bytea not null, template_version uuid not null,
    foreign key(report_id,revision) references report.monthly_revision(report_id,version)
);
revoke all on report.archive from public, eam_app;
grant select, insert, update on report.archive to eam_app;
create table report.saved_query (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    name text not null, definition jsonb not null, shared_role uuid, active boolean not null default true
);
revoke all on report.saved_query from public, eam_app;
grant select, insert, update on report.saved_query to eam_app;
revoke update on report.monthly_revision,report.archive,report.kpi_target,report.period_lock from eam_app;
create table report.kpi_definition (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    code text not null, label text not null, note text not null, sort_order integer not null,
    enabled boolean not null, unique(code,version)
);
revoke all on report.kpi_definition from public, eam_app;
grant select, insert, update on report.kpi_definition to eam_app;
create table report.manual_reminder (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    report_id uuid not null references report.monthly_report, recipient uuid not null, unique(report_id,recipient)
);
revoke all on report.manual_reminder from public, eam_app;
grant select, insert, update on report.manual_reminder to eam_app;
revoke update on report.kpi_definition, report.manual_reminder from eam_app;

-- 试算按来源身份和完整范围隔离。归档关联同事务写入的不可变月报修订。
create table report.kpi_value (
    kpi_code text not null,period_kind varchar(6) not null,period varchar(10) not null,
    dim_type varchar(16) not null,dim_key varchar(64) not null,value numeric,numerator numeric,denominator numeric,
    frozen boolean not null default false,computed_at timestamptz not null,edition text not null,
    report_id uuid references report.monthly_report,revision integer,
    check((frozen and report_id is not null and revision is not null and dim_type='MONTHLY_REPORT'
        and dim_key=report_id::text and period_kind='MONTH') or
        (not frozen and report_id is null and revision is null and dim_type='SCOPED_TRIAL')),
    primary key(kpi_code,period_kind,period,dim_type,dim_key)
);
revoke all on report.kpi_value from public,eam_app;
grant select,insert,update(value,numerator,denominator,computed_at,edition) on report.kpi_value to eam_app;
create function report.keep_frozen_value() returns trigger language plpgsql as $$
begin
    if old.frozen then raise exception '已发布指标不得更改'; end if;
    return new;
end;
$$;
create trigger keep_frozen_value before update on report.kpi_value for each row execute function report.keep_frozen_value();
