-- Q-644 业务原件与同步日志分别留存，同事务生效。没有回执不等于已证明回滚。
create table maint.sync_receipt(
 op_id uuid primary key,user_id uuid not null,device_id uuid not null,op_type varchar(64) not null,
 request_sha256 varchar(64) not null,entity_id uuid not null,equipment_id uuid not null,wo_id uuid not null,
 action_version int not null,file_ids uuid[] not null,created_at timestamptz not null,
 unique(wo_id,action_version),foreign key(wo_id,action_version) references maint.wo_action(wo_id,version)
);
revoke all on maint.sync_receipt from public,eam_app;
grant select,insert on maint.sync_receipt to eam_app;
