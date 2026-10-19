-- WP-1.7 Q-109：规则行是版本化业务配置，草稿移除时保留行记录。
alter table sys.rule_row
    add column deleted_at timestamptz,
    add column deleted_by uuid;

alter table sys.rule_row
    drop constraint ux_rule_row_seq;

create unique index ux_rule_row_active_seq
    on sys.rule_row (version_id, seq)
    where deleted_at is null;
