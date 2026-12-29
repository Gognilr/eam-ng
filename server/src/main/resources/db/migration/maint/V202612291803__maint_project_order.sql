create table maint.project_order (
    wo_id uuid primary key references maint.work_order(id),project_id uuid not null,
    subitem_id uuid unique,source_version integer,created_at timestamptz not null,created_by uuid not null,
    check ((subitem_id is null) <> (source_version is null))
);
create unique index ux_wo_project_origin on maint.project_order(project_id) where source_version is not null;
grant select,insert on maint.project_order to eam_app;
