-- WP-1.14 / Q-677：只登记打印结果下载期限，保留既有配置和打印记录。
insert into sys.cfg_param (code, module_code, name, value_type, default_value, description)
values ('print.pdf.download-days', 'print', '打印结果下载有效天数', 'INTEGER', '7', 'Q-677 从成功生成起算，到期仅停止下载')
on conflict (code) do nothing;
