-- Q-580/581：拥有方生成的在线执行动作证明，追加保留，不接受客户端自报身份。
create table asset.equipment_change_action (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid not null,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    change_id uuid not null references asset.equipment_change(id) on delete restrict,
    equipment_id uuid not null references asset.equipment(id) on delete restrict,
    source_version integer not null check (source_version >= 0),
    action_code varchar(16) not null check (action_code = 'EXECUTE'),
    executed_at timestamptz not null,
    operator_name varchar(200) not null check (length(trim(operator_name)) > 0),
    payload jsonb not null check (jsonb_typeof(payload) = 'object'),
    source_snapshot jsonb not null check (jsonb_typeof(source_snapshot) = 'object'),
    constraint ux_equipment_change_action_source unique(change_id,source_version,action_code)
);
revoke all on asset.equipment_change_action from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname = 'eam_app') then
        revoke all on asset.equipment_change_action from eam_app;
        grant select, insert on asset.equipment_change_action to eam_app;
    end if;
end;
$$;
