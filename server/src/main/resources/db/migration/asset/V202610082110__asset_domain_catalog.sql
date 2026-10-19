-- 规格：B01资产域〔B〕、09第4.4节、Q-456/Q-458。允许同域多个专业根；保留既有分类。
create table asset.asset_domain (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    code varchar(32) not null unique,
    name varchar(50) not null,
    admin_org_id uuid references sys.org_unit(id) on delete restrict,
    description varchar(300),
    enabled boolean not null default true,
    constraint ck_asset_domain_code check (btrim(code) <> ''),
    constraint ck_asset_domain_name check (btrim(name) <> '')
);
comment on table asset.asset_domain is '资产域配置目录；停用保留记录及历史引用，同域可有多个专业根';
