-- 按 Warm-Flow 1.8.9 PostgreSQL 表结构，限定在 P2 审批模块的 wf 模式。
create table wf.flow_definition (
    id int8 not null primary key,
    flow_code varchar(40) not null,
    flow_name varchar(100) not null,
    model_value varchar(40) not null default 'CLASSICS',
    category varchar(100),
    version varchar(20) not null,
    is_publish int2 not null default 0,
    form_custom bpchar(1) default 'N',
    form_path varchar(100),
    activity_status int2 not null default 1,
    listener_type varchar(100),
    listener_path varchar(400),
    ext varchar(500),
    create_time timestamp,
    create_by varchar(64) default '',
    update_time timestamp,
    update_by varchar(64) default '',
    del_flag bpchar(1) default '0',
    tenant_id varchar(40)
);

create table wf.flow_node (
    id int8 not null primary key,
    node_type int2 not null,
    definition_id int8 not null,
    node_code varchar(100) not null,
    node_name varchar(100),
    permission_flag varchar(200),
    node_ratio varchar(200),
    coordinate varchar(100),
    any_node_skip varchar(100),
    listener_type varchar(100),
    listener_path varchar(400),
    form_custom bpchar(1) default 'N',
    form_path varchar(100),
    version varchar(20) not null,
    create_time timestamp,
    create_by varchar(64) default '',
    update_time timestamp,
    update_by varchar(64) default '',
    ext text,
    del_flag bpchar(1) default '0',
    tenant_id varchar(40)
);

create table wf.flow_skip (
    id int8 not null primary key,
    definition_id int8 not null,
    now_node_code varchar(100) not null,
    now_node_type int2,
    next_node_code varchar(100) not null,
    next_node_type int2,
    skip_name varchar(100),
    skip_type varchar(40),
    skip_condition varchar(200),
    coordinate varchar(100),
    create_time timestamp,
    create_by varchar(64) default '',
    update_time timestamp,
    update_by varchar(64) default '',
    del_flag bpchar(1) default '0',
    tenant_id varchar(40)
);

create table wf.flow_instance (
    id int8 not null primary key,
    definition_id int8 not null,
    business_id varchar(40) not null,
    node_type int2 not null,
    node_code varchar(40) not null,
    node_name varchar(100),
    variable text,
    flow_status varchar(20) not null,
    activity_status int2 not null default 1,
    def_json text,
    create_time timestamp,
    create_by varchar(64) default '',
    update_time timestamp,
    update_by varchar(64) default '',
    ext varchar(500),
    del_flag bpchar(1) default '0',
    tenant_id varchar(40)
);

create table wf.flow_task (
    id int8 not null primary key,
    definition_id int8 not null,
    instance_id int8 not null,
    node_code varchar(100) not null,
    node_name varchar(100),
    node_type int2 not null,
    flow_status varchar(20) not null,
    form_custom bpchar(1) default 'N',
    form_path varchar(100),
    create_time timestamp,
    create_by varchar(64) default '',
    update_time timestamp,
    update_by varchar(64) default '',
    del_flag bpchar(1) default '0',
    tenant_id varchar(40)
);

create table wf.flow_his_task (
    id int8 not null primary key,
    definition_id int8 not null,
    instance_id int8 not null,
    task_id int8 not null,
    node_code varchar(100),
    node_name varchar(100),
    node_type int2,
    target_node_code varchar(200),
    target_node_name varchar(200),
    approver varchar(40),
    cooperate_type int2 not null default 0,
    collaborator varchar(500),
    skip_type varchar(10),
    flow_status varchar(20) not null,
    form_custom bpchar(1) default 'N',
    form_path varchar(100),
    ext text,
    message varchar(500),
    variable text,
    create_time timestamp,
    update_time timestamp,
    del_flag bpchar(1) default '0',
    tenant_id varchar(40)
);

create table wf.flow_user (
    id int8 not null primary key,
    "type" bpchar(1) not null,
    processed_by varchar(80),
    associated int8 not null,
    create_time timestamp,
    create_by varchar(64) default '',
    update_time timestamp,
    update_by varchar(64) default '',
    del_flag bpchar(1) default '0',
    tenant_id varchar(40)
);

create index user_processed_type on wf.flow_user using btree (processed_by, "type");
create index user_associated_idx on wf.flow_user using btree (associated);

comment on table wf.flow_definition is 'Warm-Flow 流程定义';
comment on table wf.flow_node is 'Warm-Flow 流程节点';
comment on table wf.flow_skip is 'Warm-Flow 节点跳转';
comment on table wf.flow_instance is 'Warm-Flow 流程实例';
comment on table wf.flow_task is 'Warm-Flow 待办任务';
comment on table wf.flow_his_task is 'Warm-Flow 历史任务';
comment on table wf.flow_user is 'Warm-Flow 流程用户';
