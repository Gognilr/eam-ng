create table maint.wo_execution(
 id uuid primary key default uuidv7(),wo_id uuid not null references maint.work_order(id),version int not null,
 actor uuid not null,acted_at timestamptz not null,action varchar(40) not null,
 command jsonb not null,proof jsonb,completion_id uuid references maint.wo_execution(id),unique(wo_id,version)
);
create table maint.wo_asset_source(
 action_id uuid primary key references maint.wo_execution(id),equipment_id uuid not null,kind varchar(20) not null,payload jsonb not null
);
revoke all on maint.wo_execution,maint.wo_asset_source from public,eam_app;
grant select,insert on maint.wo_execution,maint.wo_asset_source to eam_app;
