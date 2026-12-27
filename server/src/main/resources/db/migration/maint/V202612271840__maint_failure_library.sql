-- B04 §5.8、5.9。保留 Q-653 关单候选和原工单，按原动作累计，无缺省授权。
create table maint.class_phenomenon (
    id uuid primary key default uuidv7(), created_at timestamptz not null, created_by uuid not null,
    updated_at timestamptz not null, updated_by uuid not null, version integer not null default 0,
    class_id uuid not null, phenomenon_code varchar(40) not null, sort integer not null default 0,
    enabled boolean not null default true, sync_seq bigint not null, unique(class_id,phenomenon_code)
);
create index ix_class_phenomenon_sync on maint.class_phenomenon(sync_seq);
create trigger trg_class_phenomenon_sync before insert or update on maint.class_phenomenon
    for each row execute function sys.touch_sync_seq();
create table maint.pick_stat (
    kind varchar(12) not null, class_id uuid not null, code varchar(40) not null,
    use_count integer not null default 0 check(use_count>=0), last_used_at timestamptz,
    sync_seq bigint not null, primary key(kind,class_id,code)
);
create index ix_pick_stat_sync on maint.pick_stat(sync_seq);
create trigger trg_pick_stat_sync before insert or update on maint.pick_stat
    for each row execute function sys.touch_sync_seq();
create table maint.wo_pick (
    wo_id uuid not null, version integer not null, kind varchar(12) not null, class_id uuid not null,
    code varchar(40) not null, name text not null, chosen_at timestamptz not null,
    foreign key (wo_id,version) references maint.wo_action(wo_id,version),
    primary key(wo_id,version,kind)
);
create index ix_wo_pick_recommend on maint.wo_pick(class_id,kind,code,wo_id);
create table maint.fault_case_revision (
    case_id uuid not null references maint.fault_case(id), version integer not null,
    actor uuid not null, acted_at timestamptz not null, action varchar(24) not null,
    previous_title varchar(200) not null, title varchar(200) not null,
    tags varchar(40)[] not null, comment varchar(500), primary key(case_id,version)
);
revoke all on maint.class_phenomenon,maint.pick_stat,maint.wo_pick,maint.fault_case_revision from public,eam_app;
grant select,insert on maint.class_phenomenon,maint.pick_stat,maint.wo_pick,maint.fault_case_revision to eam_app;
grant update(updated_at,updated_by,version,sort,enabled) on maint.class_phenomenon to eam_app;
grant update(use_count,last_used_at) on maint.pick_stat to eam_app;
grant update(updated_at,updated_by,version,status,title,tags,typical,reviewer_id,reviewed_at) on maint.fault_case to eam_app;
