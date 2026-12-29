-- 模块启用依据来自受控批准，应用不得写入。无默认批准。
create table permit.activation_proof (
    id uuid primary key default uuidv7(), created_at timestamptz not null, created_by uuid not null,
    updated_at timestamptz not null, updated_by uuid not null, version integer not null default 0,
    operator_id uuid not null, module_version integer not null, valid_from timestamptz not null,
    valid_until timestamptz not null, withdrawn_at timestamptz, independent boolean not null,
    drill boolean not null, approved boolean not null, recovery_verified boolean not null,
    check(valid_until>valid_from)
);
revoke all on permit.activation_proof from public,eam_app;
grant select on permit.activation_proof to eam_app;
