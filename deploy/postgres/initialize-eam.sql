-- WP-1.18：仅用于尚未存在 EAM 库/账号的全新专用 PostgreSQL 18 实例。
-- 固定 DDL，不接受 SQL 文本/标识符/口令插值。口令随后用 psql \password 保护交互设置。
create role eam_owner login nosuperuser nocreatedb nocreaterole noreplication nobypassrls noinherit;
create role eam_app login nosuperuser nocreatedb nocreaterole noreplication nobypassrls noinherit;
create role eam_report_ro login nosuperuser nocreatedb nocreaterole noreplication nobypassrls noinherit;
create role eam_backup login nosuperuser nocreatedb nocreaterole replication nobypassrls noinherit;
create role eam_restore_verify_ro login nosuperuser nocreatedb nocreaterole noreplication nobypassrls noinherit;
create database eam with owner eam_owner template template0 encoding 'UTF8'
    locale_provider icu icu_locale 'zh-Hans-CN';
revoke all on database eam from public;
grant connect on database eam to eam_app, eam_report_ro, eam_restore_verify_ro;
\connect eam
create schema sys authorization eam_owner;
create schema wf authorization eam_owner;
create schema demo authorization eam_owner;
grant usage on schema sys, wf, demo to eam_app;
alter default privileges for role eam_owner in schema sys, wf, demo
    grant select, insert, update, delete on tables to eam_app;
alter default privileges for role eam_owner in schema sys, wf, demo
    grant usage, select on sequences to eam_app;
-- 审计/签名/同步不可变记录由各自新增 Flyway 迁移收回一般权限并授予指定列。
