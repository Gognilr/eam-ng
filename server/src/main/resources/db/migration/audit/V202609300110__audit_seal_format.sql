-- WP-1.12/Q-175：保留旧哈希；新记录明确使用包括终端/IP 的版本。
alter table sys.aud_log add column hash_version smallint not null default 1;
alter table sys.aud_log add constraint ck_aud_log_hash_version check (hash_version in (1, 2));
create index ix_aud_log_order on sys.aud_log (logged_at, id);
