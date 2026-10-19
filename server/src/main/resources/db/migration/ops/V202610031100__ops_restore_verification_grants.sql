-- Q-278：仅为由信息中心预建的隔离恢复身份授予迁移证据列读取。
-- 开发/测试实例不在迁移中自动创建登录角色，生产 HBA 必须先拒绝该角色。
do $$
begin
    if exists (select 1 from pg_roles where rolname = 'eam_restore_verify_ro') then
        if exists (
            select 1 from pg_roles where rolname = 'eam_restore_verify_ro'
              and (rolsuper or rolcreatedb or rolcreaterole or rolreplication or rolbypassrls or rolinherit)
        ) or exists (
            select 1 from pg_auth_members
            where member = (select oid from pg_roles where rolname = 'eam_restore_verify_ro')
        ) then
            raise exception '隔离恢复身份权限不符合 Q-278';
        end if;
        grant usage on schema public to eam_restore_verify_ro;
        grant select (installed_rank, type, version, script, checksum, success)
            on public.flyway_schema_history to eam_restore_verify_ro;
    end if;
end
$$;
