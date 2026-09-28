-- WP-1.4：菜单目录、范围规则停用、用户例外授权撤销与内置角色。
create table sys.auth_menu (
    code varchar(100) primary key,
    module_code varchar(32) not null,
    parent_code varchar(100),
    name varchar(50) not null,
    route_path varchar(200),
    icon varchar(50),
    permission_code varchar(100),
    sort integer not null default 0,
    deprecated boolean not null default false
);

create index ix_auth_menu_parent_sort
    on sys.auth_menu (parent_code, sort, code)
    where deprecated = false;

alter table sys.auth_scope_rule
    add column enabled boolean not null default true;

alter table sys.auth_user_role
    add column revoked_at timestamptz,
    add column revoked_by uuid,
    add column revoked_reason varchar(200);

create index ix_auth_user_role_active
    on sys.auth_user_role (user_id, valid_from, valid_to)
    where revoked_at is null;

insert into sys.auth_role (code, name, builtin, enabled)
values
    ('BASE', '基础权限包', true, true),
    ('SYS_ADMIN', '系统管理员', true, true),
    ('AUDITOR', '审计员', true, true)
on conflict (code) do nothing;
