create schema if not exists report;
create table report.manual_fill(
 id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid not null,
 updated_at timestamptz not null,updated_by uuid not null,version integer not null,
 owner_org_id uuid not null,specialty_code text not null,domain_code text not null,
 month date not null,kind text not null,numerator numeric,denominator numeric,reason text not null,
 op_id uuid unique not null,request jsonb not null,locked boolean not null default false,
 unique(month,owner_org_id,specialty_code,domain_code,kind,version)
);
revoke all on schema report from public;
grant usage on schema report to eam_app;
revoke all on report.manual_fill from public,eam_app;
grant select,insert,update(locked) on report.manual_fill to eam_app;
