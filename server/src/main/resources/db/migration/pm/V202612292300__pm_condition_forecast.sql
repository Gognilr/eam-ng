-- B05 §3.9。原参数与开关有值时保持原样。
insert into sys.cfg_feature_flag(code,module_code,name,enabled,description)
values('pm.condition-forecast','pm','设备状态趋势预测',false,'积累三个月有效历史并复核回测后方可启用')
on conflict(code) do nothing;
insert into sys.cfg_param(code,module_code,name,value_type,default_value,min_value,description) values
 ('pm.predict.window-days','pm','预测窗口天数','INTEGER','90','1','B05 3.9 预测窗口天数'),
 ('pm.predict.min-points','pm','预测最少测量数','INTEGER','8','2','B05 3.9 预测最少测量数'),
 ('pm.predict.lead-days','pm','预测提前天数','INTEGER','30','1','B05 3.9 预测提前天数'),
 ('pm.predict.department-tag','pm','预测工程师部门标签','STRING','EQUIP_MGMT',null,'B05 3.9 预测工程师部门标签'),
 ('pm.predict.owner-type','pm','预测属地组织类型','STRING','WORKSHOP',null,'B05 3.9 预测属地组织类型'),
 ('pm.predict.owner-duty','pm','预测属地设备员职务','STRING','WS_EQUIP_OFFICER',null,'B05 3.9 预测属地设备员职务')
on conflict(code) do nothing;

create table pm.condition_forecast (
    id uuid primary key default uuidv7(), created_at timestamptz not null, created_by uuid,
    updated_at timestamptz not null, updated_by uuid, version integer not null default 0,
    equipment_id uuid not null, installation_id uuid not null, owner_org_id uuid not null,
    specialty_code text not null, domain_code text, check_item_id uuid not null,
    item_code text not null, point_code text, unit_code text not null,
    sample_count integer not null, slope_per_day numeric not null, consistency_pct numeric not null,
    last_value numeric not null, alarm_limit numeric not null, predicted_date date not null,
    status text not null check(status in ('OPEN','CONVERTED','DISMISSED','RESOLVED')),
    body jsonb not null, result_doc_type text, result_doc_id uuid, reason text
);
create unique index ux_condition_forecast_open on pm.condition_forecast
    (equipment_id,installation_id,check_item_id,point_code,unit_code) nulls not distinct where status='OPEN';
create index ix_forecast_owner on pm.condition_forecast(owner_org_id,specialty_code,domain_code);
create index ix_forecast_equipment on pm.condition_forecast(equipment_id,updated_at);
create table pm.forecast_validation (
    id uuid primary key default uuidv7(), created_at timestamptz not null, created_by uuid not null,
    updated_at timestamptz not null, updated_by uuid not null, version integer not null default 0,
    flag_version bigint not null unique, evidence jsonb not null, reason text not null
);
revoke all on pm.condition_forecast,pm.forecast_validation from public,eam_app;
grant select,insert,update on pm.condition_forecast,pm.forecast_validation to eam_app;
