-- Q-637，处理前独立落账。最终结论仍只追加到 syn_op_log。
create table sys.syn_op_attempt (
 id uuid primary key, op_id uuid not null, attempt_no bigint not null check(attempt_no>0),
 user_id uuid not null, device_id uuid not null, device_kind varchar(32) not null,
 request_sha256 varchar(64) not null, op_type varchar(64) not null, entity_id uuid,
 device_seq bigint not null, auth_method varchar(16) not null, device_time timestamptz not null,
 received_at timestamptz not null, time_suspect boolean not null, unique(op_id,attempt_no)
);
create table sys.syn_op_review (
 attempt_id uuid not null references sys.syn_op_attempt(id),
 stage varchar(16) not null check(stage in ('PROPOSE','CONFIRM','ROLLBACK')),
 actor_id uuid not null, decision varchar(16) not null check(decision in ('APPLIED','REJECTED','RETRY')),
 evidence varchar(500) not null check(length(trim(evidence))>0), recorded_at timestamptz not null,
 primary key(attempt_id,stage),unique(attempt_id,actor_id)
);
revoke all on sys.syn_op_attempt,sys.syn_op_review from public,eam_app;
grant select,insert on sys.syn_op_attempt,sys.syn_op_review to eam_app;
