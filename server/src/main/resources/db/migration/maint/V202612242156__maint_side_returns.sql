-- Q-661 只记录库存模块实际返回的出库流水，不跨模块查库。
create table maint.wo_side_posting (
 id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid not null,
 updated_at timestamptz not null,updated_by uuid not null,version integer not null default 0,
 wo_id uuid not null, line_id uuid not null unique, txn_id uuid not null unique,
 unique(wo_id,line_id,txn_id),foreign key(line_id,wo_id) references maint.wo_side_line(id,wo_id)
);
create table maint.wo_side_return (
 id uuid primary key default uuidv7(),created_at timestamptz not null,created_by uuid not null,
 updated_at timestamptz not null,updated_by uuid not null,version integer not null default 0,
 wo_id uuid not null, wo_version integer not null,line_id uuid not null,original_txn_id uuid not null,
 qty numeric(14,4) not null check(qty>0), reason varchar(500) not null,unique(wo_id,wo_version),
 foreign key(wo_id,line_id,original_txn_id) references maint.wo_side_posting(wo_id,line_id,txn_id),
 foreign key(wo_id,wo_version) references maint.wo_action(wo_id,version)
);
revoke all on maint.wo_side_posting,maint.wo_side_return from public,eam_app;
grant select,insert on maint.wo_side_posting,maint.wo_side_return to eam_app;
