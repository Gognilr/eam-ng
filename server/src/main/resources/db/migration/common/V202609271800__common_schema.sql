create schema if not exists sys;
create schema if not exists wf;
create schema if not exists demo;

create table if not exists sys.scheduled_tasks (
    task_name text not null,
    task_instance text not null,
    task_data bytea,
    execution_time timestamptz not null,
    picked boolean not null,
    picked_by text,
    last_success timestamptz,
    last_failure timestamptz,
    consecutive_failures integer,
    last_heartbeat timestamptz,
    version bigint not null,
    priority smallint,
    primary key (task_name, task_instance)
);

create index if not exists execution_time_idx on sys.scheduled_tasks (execution_time);
create index if not exists last_heartbeat_idx on sys.scheduled_tasks (last_heartbeat);
create index if not exists priority_execution_time_idx
    on sys.scheduled_tasks (priority desc, execution_time asc);
