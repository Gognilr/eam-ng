-- Spring Modulith 2.1.1 V2 PostgreSQL 结构；由 Flyway 所有者创建，运行账号不得执行 DDL。
create table if not exists sys.event_publication
(
    id                     uuid        not null primary key,
    listener_id            text        not null,
    event_type             text        not null,
    serialized_event       text        not null,
    publication_date       timestamptz not null,
    completion_date        timestamptz,
    status                 text,
    completion_attempts    integer,
    last_resubmission_date timestamptz
);

create index if not exists event_publication_serialized_event_hash_idx
    on sys.event_publication using hash (serialized_event);
create index if not exists event_publication_by_completion_date_idx
    on sys.event_publication (completion_date);

revoke all privileges on table sys.event_publication from public;

do $$
begin
    if exists (select 1 from pg_roles where rolname = 'eam_app') then
        revoke all privileges on table sys.event_publication from eam_app;
        grant select, insert on table sys.event_publication to eam_app;
        grant update (status, completion_date, completion_attempts, last_resubmission_date)
            on table sys.event_publication to eam_app;
    end if;
end $$;
