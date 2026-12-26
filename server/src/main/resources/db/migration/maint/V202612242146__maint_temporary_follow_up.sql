-- Q-660 类型映射由设备岗配置，历史无来源时不回填。
alter table maint.wo_type add column follow_up_type_code varchar(32) references maint.wo_type(code);
alter table maint.work_order
 add column follow_up_of_wo_id uuid references maint.work_order(id),
 add column temporary_fact_id uuid unique references maint.wo_execution(id),
 add constraint ck_wo_temporary_pair check ((follow_up_of_wo_id is null)=(temporary_fact_id is null) and (follow_up_of_wo_id is null or (source_type='FOLLOW_UP' and follow_up_of_wo_id<>id))),
 add constraint uk_wo_temporary_fact unique(id,temporary_fact_id);
create index ix_wo_follow_up on maint.work_order(follow_up_of_wo_id) where follow_up_of_wo_id is not null;
create table maint.wo_temporary_use(
 id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid not null,
 updated_at timestamptz not null,updated_by uuid not null,version integer not null default 0,
 completion_id uuid not null unique references maint.wo_execution(id),
 fact_id uuid not null references maint.wo_execution(id),follow_up_id uuid not null,
 foreign key(follow_up_id,fact_id) references maint.work_order(id,temporary_fact_id)
);
revoke all on maint.wo_temporary_use from public,eam_app;
grant select,insert on maint.wo_temporary_use to eam_app;
