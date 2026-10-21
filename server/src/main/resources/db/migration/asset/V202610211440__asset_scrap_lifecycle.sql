-- Q-584/585负责人确认：本次提交恢复依据及真实后台执行记录；只追加迁移。
alter table asset.equipment_change_action drop constraint equipment_change_action_action_code_check;
alter table asset.equipment_change_action add constraint equipment_change_action_action_code_check
    check(action_code in ('EXECUTE','SUBMIT','RESTORE','CANCEL_RESTORE','SCRAP_EXECUTE'));
alter table asset.business_write_receipt drop constraint ck_business_write_kind;
alter table asset.business_write_receipt add constraint ck_business_write_kind
    check(write_kind in ('USE_STATUS','TECH_STATUS','EVENT','INSTALLATION','SCRAP'));
create table asset.scrap_claim (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(), created_by uuid not null,
    updated_at timestamptz, updated_by uuid, version integer not null default 0,
    change_id uuid not null references asset.equipment_change(id) on delete restrict,
    equipment_id uuid not null references asset.equipment(id) on delete restrict,
    source_version integer not null check(source_version>=0),
    submitted_at timestamptz not null,
    equipment_snapshot jsonb not null check(jsonb_typeof(equipment_snapshot)='object'),
    released_at timestamptz,
    release_action_id uuid references asset.equipment_change_action(id) on delete restrict,
    constraint ux_scrap_claim_submission unique(change_id,source_version),
    constraint ck_scrap_claim_release check((released_at is null)=(release_action_id is null))
);
create unique index ux_scrap_claim_active_equipment on asset.scrap_claim(equipment_id) where released_at is null;
create table asset.scrap_execution (
    id uuid primary key default uuidv7(),
    change_id uuid not null references asset.equipment_change(id) on delete restrict,
    source_version integer not null check(source_version>=0),
    instance_id uuid not null, completion_id uuid not null,
    actor_id uuid not null, operator_name varchar(50) not null check(length(trim(operator_name))>0),
    action_code varchar(16) not null check(action_code='RESTORE'),
    executed_at timestamptz not null,
    result varchar(16) not null check(result='RESTORED'),
    constraint ux_scrap_execution_completion unique(change_id,completion_id)
);
revoke all on asset.scrap_claim,asset.scrap_execution from public;
do $$ begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        revoke all on asset.scrap_claim,asset.scrap_execution from eam_app;
        grant select,insert,update on asset.scrap_claim to eam_app;
        grant select,insert on asset.scrap_execution to eam_app;
    end if;
end; $$;
insert into sys.cfg_param(code,module_code,name,value_type,description)
values('asset.change.restore-actor-id','asset','报废恢复后台责任账号','STRING','Q-585：显式配置真实人员关联账号UUID，无默认身份；缺失、停用或撤权拒绝消费');
