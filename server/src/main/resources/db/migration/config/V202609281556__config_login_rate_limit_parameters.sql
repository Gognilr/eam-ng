-- Q-041：Web 登录接口按规范化账号计数，默认每滚动 60 秒最多 10 次。
insert into sys.cfg_param (
    code, module_code, name, value_type, default_value, description
)
values
    ('iam.login.rate-limit.max-requests', 'iam', 'Web 登录请求窗口上限', 'INTEGER', '10', 'Q-041、P1 3.3：规范化账号在滚动窗口内的口令登录请求数'),
    ('iam.login.rate-limit.window-seconds', 'iam', 'Web 登录请求窗口时长', 'INTEGER', '60', 'Q-041、P1 3.3：滚动登录请求窗口秒数')
on conflict (code) do nothing;
