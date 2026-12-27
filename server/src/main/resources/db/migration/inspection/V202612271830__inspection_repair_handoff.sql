alter table inspection.anomaly_branch
    add column draft_id uuid unique,
    add column pending_wo_id uuid unique,
    add column work_version integer,
    add constraint ck_anomaly_work_branch check
        (pending_wo_id is null or (target_type='WO' and draft_id is not null
            and (target_id is null or pending_wo_id=target_id)));
