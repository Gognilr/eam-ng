-- B02 §5、Q-598 仅机旁库，外部已出库不得在此重复入账。
create schema if not exists spare;
create table spare.side_store(
 id uuid primary key default uuidv7(),code varchar(32) not null unique,name varchar(100) not null,
 location_id uuid not null,owner_org_id uuid not null,keeper_person_id uuid,enabled boolean not null,
 created_at timestamptz not null default now(),created_by uuid,updated_at timestamptz,updated_by uuid,version int not null default 0
);
create table spare.side_item(
 id uuid primary key default uuidv7(),store_id uuid not null references spare.side_store(id),
 inv_code varchar(60),item_name varchar(255) not null,unit varchar(20) not null,qty numeric(14,4) not null check(qty>=0),
 created_at timestamptz not null default now(),created_by uuid,updated_at timestamptz,updated_by uuid,version int not null default 0,
 unique(store_id,inv_code),unique(store_id,id)
);
create table spare.side_txn(
 id uuid primary key default uuidv7(),store_id uuid not null,item_id uuid not null,direction varchar(8) not null check(direction in ('OUT','RETURN')),
 qty numeric(14,4) not null check(qty>0),qty_after numeric(14,4) not null check(qty_after>=0),
 txn_at timestamptz not null,created_at timestamptz not null,created_by uuid not null,wo_id uuid not null,wo_no varchar(40) not null,
 wo_part_id uuid not null,source_change_id uuid not null unique,original_txn_id uuid references spare.side_txn(id),
 check((direction='RETURN')=(original_txn_id is not null)),foreign key(store_id,item_id) references spare.side_item(store_id,id)
);
create index ix_side_txn_source on spare.side_txn(original_txn_id);
revoke all on schema spare from public;
grant usage on schema spare to eam_app;
revoke all on spare.side_store,spare.side_item,spare.side_txn from public,eam_app;
grant select on spare.side_store,spare.side_item,spare.side_txn to eam_app;
grant update(qty,updated_at,updated_by,version) on spare.side_item to eam_app;
grant insert on spare.side_txn to eam_app;
