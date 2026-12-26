-- WP-1.0 / Q-669：仅示例草稿使用。手机来源快照保留原时文本，办理和接收时间沿用 P4。
alter table demo.demo_request
    add column local_op_id uuid,
    add column local_snapshot jsonb,
    add constraint ck_demo_request_local_source
        check ((local_op_id is null) = (local_snapshot is null));

create unique index ux_demo_request_local_op_id on demo.demo_request (local_op_id)
    where local_op_id is not null;
