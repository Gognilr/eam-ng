-- Q-583：每次真实提交的实例关联，仅追加，禁止旧实例作用于新提交。
create table asset.equipment_change_approval (
    id uuid primary key default uuidv7(),
    change_id uuid not null references asset.equipment_change(id) on delete restrict,
    source_version integer not null check (source_version>=0),
    instance_id uuid not null,
    gate_code varchar(32) not null,
    created_at timestamptz not null,
    created_by uuid not null,
    constraint ux_equipment_change_approval_version unique(change_id,source_version),
    constraint ux_equipment_change_approval_instance unique(instance_id)
);
revoke all on asset.equipment_change_approval from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        revoke all on asset.equipment_change_approval from eam_app;
        grant select,insert on asset.equipment_change_approval to eam_app;
    end if;
end;
$$;
