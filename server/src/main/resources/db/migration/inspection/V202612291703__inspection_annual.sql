create table inspection.annual_equipment(
 check_id uuid primary key references inspection.special_check(id),equipment_id uuid not null,task_id uuid not null unique
);
revoke all on inspection.annual_equipment from public,eam_app;
grant select,insert on inspection.annual_equipment to eam_app;
