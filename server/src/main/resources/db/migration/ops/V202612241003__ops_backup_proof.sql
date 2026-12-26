-- Q-639 旧报告保留，不能由实际运行时刻倒推出计划日或验证结果。
alter table sys.ops_backup_run
    add column planned_day date,
    add column run_id uuid,
    add column backup_id varchar(32),
    add column backup_manifest_sha256 varchar(64),
    add column verification varchar(32);
create index ix_ops_backup_run_id on sys.ops_backup_run(run_id) where run_id is not null;
create index ix_ops_backup_artifact on sys.ops_backup_run(target,backup_id) where backup_id is not null;
create index ix_ops_backup_planned on sys.ops_backup_run(planned_day,finished_at desc) where kind='DB_FULL';
