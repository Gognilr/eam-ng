-- Q-459：以追加迁移修复已执行域表的运行角色授权，不回改建表脚本。
revoke all on asset.asset_domain from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname='eam_app') then
        grant usage on schema asset to eam_app;
        revoke all on asset.asset_domain from eam_app;
        grant select,insert,update on asset.asset_domain to eam_app;
    end if;
end;
$$;
