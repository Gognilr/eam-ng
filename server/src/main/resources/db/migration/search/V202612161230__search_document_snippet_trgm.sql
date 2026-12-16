-- WP-2.8：设备编号、当前安装位号及名称支持字面子串查询；沿用已有 pg_trgm。
create index ix_srch_doc_snippet_trgm on sys.srch_doc using gin(snippet gin_trgm_ops) where enabled;
