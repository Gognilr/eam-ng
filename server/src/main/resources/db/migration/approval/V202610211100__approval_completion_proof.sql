-- Q-583：真实审批结束事务产生的不可变完成事实，不由收到的回调创建。
create table wf.apv_completion (
    id uuid primary key default uuidv7(),
    instance_id uuid not null references wf.apv_instance(id) on delete restrict,
    doc_type varchar(40) not null,
    doc_id uuid not null,
    gate_code varchar(32) not null,
    result varchar(16) not null check (result in ('APPROVED','REJECTED','RETURNED','WITHDRAWN')),
    last_opinion text,
    completed_at timestamptz not null,
    constraint ux_apv_completion_instance unique(instance_id)
);
revoke all on wf.apv_completion from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        revoke all on wf.apv_completion from eam_app;
        grant select,insert on wf.apv_completion to eam_app;
    end if;
end;
$$;
