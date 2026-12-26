-- Q-642 不可变换装原件。保留双方各自的审批、动作和来源回执。
create table asset.equipment_replacement (
    remove_id uuid primary key references asset.equipment_change(id),
    install_id uuid not null unique references asset.equipment_change(id),
    original_id uuid not null references asset.equipment(id),
    replacement_id uuid not null references asset.equipment(id),
    location_id uuid not null references asset.location(id),
    history_id uuid not null references asset.install_hist(id),
    original_version integer not null,
    replacement_version integer not null,
    location_version integer not null,
    check(remove_id<>install_id and original_id<>replacement_id)
);
revoke all on asset.equipment_replacement from public,eam_app;
grant select,insert on asset.equipment_replacement to eam_app;
