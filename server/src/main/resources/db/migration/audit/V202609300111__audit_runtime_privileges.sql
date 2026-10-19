-- WP-1.12/Q-176：安装脚本先建运行角色；独立无账号测试环境无需创建角色。
revoke all privileges on sys.aud_log, sys.aud_log_default, sys.aud_digest from public;
revoke all privileges (id, logged_at, category, action, module_code, doc_type, doc_id, operator_id, operator_name, device_id, ip, summary, detail, prev_hash, hash, sealed_at, hash_version) on sys.aud_log, sys.aud_log_default from public;
revoke all privileges (day, record_count, last_hash, created_at) on sys.aud_digest from public;

do $$
begin
    if exists (select 1 from pg_roles where rolname = 'eam_app') then
        revoke all privileges on sys.aud_log, sys.aud_log_default, sys.aud_digest from eam_app;
        revoke all privileges (id, logged_at, category, action, module_code, doc_type, doc_id, operator_id, operator_name, device_id, ip, summary, detail, prev_hash, hash, sealed_at, hash_version) on sys.aud_log, sys.aud_log_default from eam_app;
        revoke all privileges (day, record_count, last_hash, created_at) on sys.aud_digest from eam_app;
        grant select, insert on sys.aud_log, sys.aud_log_default, sys.aud_digest to eam_app;
        grant update (prev_hash, hash, sealed_at) on sys.aud_log, sys.aud_log_default to eam_app;
    end if;
end
$$;
