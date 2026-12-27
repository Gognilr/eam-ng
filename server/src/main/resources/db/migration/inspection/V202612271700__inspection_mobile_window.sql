-- WP-3.2 B03 §8.3 仅配置下载范围，不改变任务生成和补交时限。
insert into sys.cfg_param(code,module_code,name,value_type,default_value,description) values
 ('inspection.pull-past-hours','inspection','巡检下载回看小时数','INTEGER','2','B03 第 8.3 节，下载窗口向前覆盖的小时数'),
 ('inspection.pull-future-hours','inspection','巡检下载预取小时数','INTEGER','12','B03 第 8.3 节，下载窗口向后覆盖的小时数')
on conflict(code) do nothing;
