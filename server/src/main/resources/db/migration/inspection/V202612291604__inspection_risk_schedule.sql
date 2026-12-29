alter table inspection.plan add column risk_paused boolean not null default false,
    add column risk_equipment uuid,add column risk_item uuid,add column risk_content text;
create unique index ux_plan_measure on inspection.plan(risk_measure_id) where risk_check;
alter table inspection.task add column risk_measure_id uuid,add column risk_equipment uuid,
    add column risk_item uuid,add column risk_content text;
grant update(risk_paused,risk_equipment,risk_item,risk_content,risk_check,risk_measure_id) on inspection.plan to eam_app;
