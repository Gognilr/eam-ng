-- Q-640 单笔办理依据不可改写。原核对结果和一次性消费仍由 Q-638 管理。
create table asset.equipment_application (
 review_id uuid primary key references asset.equipment_review(id),
 previous_id uuid unique references asset.equipment_application(review_id),
 request_body jsonb not null check(jsonb_typeof(request_body)='object'),
 reason text not null check(length(btrim(reason))>0 and length(reason)<=500)
);
revoke all on asset.equipment_application from public,eam_app;
grant select,insert on asset.equipment_application to eam_app;
