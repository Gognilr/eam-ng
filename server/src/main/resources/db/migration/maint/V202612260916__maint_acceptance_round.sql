-- Q-665 完工时锁定当轮规则结果，只保留真实发生的轮次。
create table maint.wo_acceptance_round(
 id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid not null,
 updated_at timestamptz not null,updated_by uuid not null,version integer not null default 0,
 wo_id uuid not null references maint.work_order(id),round_no integer not null check(round_no>=0),
 completion_id uuid not null unique references maint.wo_execution(id),
 rule_id uuid not null,level_snapshot jsonb not null check(jsonb_typeof(level_snapshot)='object'),
 unique(wo_id,round_no)
);
revoke all on maint.wo_acceptance_round from public,eam_app;
grant select,insert on maint.wo_acceptance_round to eam_app;
