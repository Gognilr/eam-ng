-- Q-230：运行角色只可读取或登记同步不可变最终结果。
revoke all privileges on table sys.syn_op_log from public;
revoke all privileges on table sys.syn_op_log from eam_app;
grant select, insert on table sys.syn_op_log to eam_app;