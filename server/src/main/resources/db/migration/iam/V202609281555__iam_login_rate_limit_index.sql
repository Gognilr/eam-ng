-- Q-041：支持按规范化账号和时间窗口统计 Web 口令登录请求。
create index ix_iam_login_log_web_password_username_time
    on sys.iam_login_log (lower(username), logged_at)
    where login_type = 'PASSWORD'
      and channel = 'WEB'
      and result <> 'RATE_LIMITED';
