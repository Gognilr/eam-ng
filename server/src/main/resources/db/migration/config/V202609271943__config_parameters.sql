-- WP-1.0：系统参数表，供平台模块通过 ParamApi 读取（P3）。
create table sys.cfg_param (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    code varchar(100) not null unique,
    module_code varchar(32) not null,
    name varchar(100) not null,
    value_type varchar(16) not null,
    value text,
    default_value text,
    min_value varchar(30),
    max_value varchar(30),
    description varchar(500) not null,
    editable boolean not null default true
);

-- P1、P3 中代码运行必需的内置参数默认值；dev/test 可由默认配置包覆盖。
insert into sys.cfg_param (code, module_code, name, value_type, default_value, description)
values
    ('iam.password.min-length', 'iam', '口令最小长度', 'INTEGER', '8', 'P1 3.3 口令最小长度'),
    ('iam.password.min-classes', 'iam', '口令复杂度类别数', 'INTEGER', '3', 'P1 3.3 大写、小写、数字、符号中至少类别数'),
    ('iam.password.expire-days', 'iam', '口令有效期', 'INTEGER', '180', 'P1 3.3，0 表示不过期'),
    ('iam.password.history', 'iam', '口令历史次数', 'INTEGER', '5', 'P1 3.3 不能与最近几次相同'),
    ('iam.login.max-fails', 'iam', '连续登录失败次数', 'INTEGER', '5', 'P1 3.3'),
    ('iam.login.lock-minutes', 'iam', '登录锁定时长', 'INTEGER', '30', 'P1 3.3'),
    ('iam.session.idle-minutes', 'iam', 'Web 会话空闲超时', 'INTEGER', '30', 'P1 3.3'),
    ('file.av.required', 'file', '病毒扫描是否必需', 'BOOLEAN', 'true', 'P3 3.2，生产环境扫描器不可用时拒绝上传'),
    ('file.image.max-edge', 'file', '图片长边压缩像素', 'INTEGER', '1920', 'P3 3.2 图片压缩参数'),
    ('file.thumbnail.max-edge', 'file', '缩略图长边像素', 'INTEGER', '320', 'P3 3.2 缩略图参数')
on conflict (code) do nothing;
