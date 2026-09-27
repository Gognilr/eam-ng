-- WP-1.0：仅 dev、test 环境使用的 DEMO_REQ 主表（P5）。
create table demo.demo_request (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    title varchar(200) not null,
    description text,
    owner_org_id uuid not null references sys.org_unit(id),
    applicant_user_id uuid not null references sys.iam_user(id),
    approver_user_id uuid not null references sys.iam_user(id),
    status varchar(32) not null,
    rule_versions jsonb not null,
    approval_instance_id uuid references wf.apv_instance(id)
);

create index ix_demo_request_owner_org on demo.demo_request (owner_org_id, created_at desc);
create index ix_demo_request_applicant on demo.demo_request (applicant_user_id, created_at desc);
