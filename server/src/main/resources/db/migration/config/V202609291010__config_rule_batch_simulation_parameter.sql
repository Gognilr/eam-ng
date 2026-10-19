-- WP-1.7：规则批量试算的历史时间窗默认配置（P2 1.5）。
insert into sys.cfg_param (code, module_code, name, value_type, default_value, description)
values (
    'rule.batch-simulation-lookback-months',
    'rule',
    '规则批量试算历史时间窗（月）',
    'INTEGER',
    '12',
    'P2 第 1.5 节：规则批量试算历史单据时间窗'
)
on conflict (code) do nothing;
