-- B04 §5.4。首级快照保持原格式，序号从 1 起。历史轮不补造结果。
create table maint.wo_acceptance_level (
 completion_id uuid not null references maint.wo_acceptance_round(completion_id),
 level_no integer not null check(level_no>0), snapshot jsonb not null check(jsonb_typeof(snapshot)='object'),
 primary key(completion_id,level_no)
);
create table maint.wo_acceptance_result (
 execution_id uuid primary key references maint.wo_execution(id), wo_id uuid not null,
 wo_version integer not null, completion_id uuid not null, level_no integer not null,
 signature_id uuid not null, unique(wo_id,wo_version), unique(completion_id,level_no),
 foreign key(wo_id,wo_version) references maint.wo_execution(wo_id,version),
 foreign key(completion_id,level_no) references maint.wo_acceptance_level(completion_id,level_no)
);
-- 原实领和退回动作引用唯一机旁流水。原完工扣料仍由 wo_side_posting 管理。
create table maint.wo_issue_ref (
 action_id uuid primary key references maint.wo_action(id), txn_id uuid not null unique
);
create unique index uq_wo_external_issue on maint.wo_action(wo_id,(details->>'source'),(details->>'reference'))
 where action='issue' and details->>'source' in ('WAREHOUSE','SERVICE');
create table maint.work_rate (
 id uuid primary key default uuidv7(), created_at timestamptz not null,created_by uuid not null,
 updated_at timestamptz not null,updated_by uuid not null,version integer not null default 0,
 kind varchar(10) not null check(kind in ('LABOR','MACHINE')),code varchar(32) not null,
 unit_kind varchar(10) not null,name varchar(100) not null,unit varchar(10) not null,
 price numeric(10,2) not null check(price>=0), effective_from date not null, effective_to date,
 check(effective_to is null or effective_to>=effective_from),unique(kind,code,unit_kind,effective_from)
);
revoke all on maint.wo_acceptance_level,maint.wo_acceptance_result,maint.wo_issue_ref,maint.work_rate from public,eam_app;
grant select,insert on maint.wo_acceptance_level,maint.wo_acceptance_result,maint.wo_issue_ref,maint.work_rate to eam_app;

create table maint.wo_signed_acceptance (
 signature_id uuid primary key, wo_id uuid not null references maint.work_order(id), wo_version integer not null,
 actor uuid not null, signed_at timestamptz not null, content jsonb not null, unique(wo_id,wo_version)
);
revoke all on maint.wo_signed_acceptance from public,eam_app;
grant select,insert on maint.wo_signed_acceptance to eam_app;

create table maint.wo_completion_fact (
 completion_id uuid not null references maint.wo_execution(id), action_id uuid not null references maint.wo_action(id),
 primary key(completion_id,action_id)
);
revoke all on maint.wo_completion_fact from public,eam_app;
grant select,insert on maint.wo_completion_fact to eam_app;

create table maint.wo_completion_quality (
 completion_id uuid primary key references maint.wo_execution(id), round_id uuid not null references maint.wo_execution(id),
 plan_id uuid not null, snapshot jsonb not null check(jsonb_typeof(snapshot)='array')
);
revoke all on maint.wo_completion_quality from public,eam_app;
grant select,insert on maint.wo_completion_quality to eam_app;
create index ix_wo_acceptance_signature on maint.wo_acceptance_result(signature_id);
