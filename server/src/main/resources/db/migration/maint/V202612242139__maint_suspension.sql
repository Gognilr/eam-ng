-- Q-659 旧工单无提交快照时不补猜计时规则。办理历史与暂停区间在同一事务落账。
alter table maint.wo_action add column pause_stops_clock boolean; -- Q-662 只随提交动作首次写入
create table maint.wo_suspension(
 id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid not null,
 updated_at timestamptz not null,updated_by uuid not null,version integer not null default 0,
 wo_id uuid not null references maint.work_order(id),
 reason_code varchar(32) not null, reason_text varchar(300) not null,
 started_at timestamptz not null,ended_at timestamptz,stops_clock boolean not null,
 started_version integer not null,ended_version integer,
 minutes integer generated always as (floor(extract(epoch from ended_at-started_at)/60)::integer) stored,
 check ((ended_at is null)=(ended_version is null)),
 check (ended_at>=started_at and ended_version>started_version),
 unique (wo_id,started_version),unique(wo_id,ended_version),
 foreign key(wo_id,started_version) references maint.wo_action(wo_id,version) deferrable initially deferred,
 foreign key(wo_id,ended_version) references maint.wo_execution(wo_id,version)
);
create unique index uk_wo_suspension_open on maint.wo_suspension(wo_id) where ended_at is null;
revoke all on maint.wo_suspension from public,eam_app;
grant select,insert,update(ended_at,ended_version,updated_at,updated_by,version) on maint.wo_suspension to eam_app;
