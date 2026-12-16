-- Q-593：映射与任务同时留存；前 100 行仅用于展示，不作为确认依据。
alter table sys.imp_job
    add column source_sha256 varchar(64),
    add column row_intents jsonb not null default '{}',
    add column replayed_rows integer not null default 0 check (replayed_rows >= 0);
alter table sys.imp_error alter column column_key type text;
