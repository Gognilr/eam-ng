-- Q-207：留存请求时的不可变发布版本；保留旧技术任务历史。
alter table sys.prt_job add column template_version_id uuid references sys.prt_template_version(id) on delete restrict;
update sys.prt_job set status='FAILED',finished_at=current_timestamp,updated_at=current_timestamp,version=version+1
where status='RUNNING' and template_version_id is null;
alter table sys.prt_job add constraint ck_prt_job_running_version check(status<>'RUNNING' or template_version_id is not null);
