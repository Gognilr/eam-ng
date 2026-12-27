alter table inspection.record add column item_version integer, add column unit_code varchar(20);
-- 既有原件只从同一任务冻结的项目解析，不按当前设备标准回填。
