-- Q-657 工单实耗，来源变动号与稳定用料行均由服务器分配。
create table maint.wo_side_usage (
 id uuid primary key default uuidv7(), created_at timestamptz not null,created_by uuid not null,
 updated_at timestamptz not null,updated_by uuid not null,version integer not null default 0,
 wo_id uuid not null references maint.work_order(id),wo_version integer not null,equipment_id uuid not null,
 round_id uuid not null references maint.wo_execution(id),
 unique(wo_id,wo_version),unique(id,wo_id),
 foreign key(wo_id,wo_version) references maint.wo_action(wo_id,version)
);
create table maint.wo_side_line (
 id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid not null,
 updated_at timestamptz not null,updated_by uuid not null,version integer not null default 0,
 wo_id uuid not null references maint.work_order(id),change_id uuid not null unique default uuidv7(),
 store_id uuid not null,item_id uuid not null,item_name varchar(255) not null,unit varchar(40) not null,
 qty numeric(14,4) not null check(qty>0),part varchar(120) not null,unique(id,wo_id)
);
create table maint.wo_side_entry (
 usage_id uuid not null,line_id uuid not null,wo_id uuid not null,
 primary key(usage_id,line_id),foreign key(usage_id,wo_id) references maint.wo_side_usage(id,wo_id),
 foreign key(line_id,wo_id) references maint.wo_side_line(id,wo_id)
);
revoke all on maint.wo_side_usage,maint.wo_side_line,maint.wo_side_entry from public,eam_app;
grant select,insert on maint.wo_side_usage,maint.wo_side_line,maint.wo_side_entry to eam_app;
