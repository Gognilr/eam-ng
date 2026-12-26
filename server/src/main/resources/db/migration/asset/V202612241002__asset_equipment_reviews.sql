-- Q-638。仅授权申请人对审批原快照写一次。主档、变动与历史审批均不改表。
create table asset.equipment_review (
 id uuid primary key, applicant_id uuid not null, submitted_at timestamptz not null,
 instance_id uuid not null unique, result varchar(16) not null default 'PENDING'
 check(result in ('PENDING','APPROVED','WITHDRAWN','RETURNED','REJECTED')),
 reviewer_id uuid, completed_at timestamptz, completion_id uuid unique,
 check(result <> 'APPROVED' or (reviewer_id is not null and reviewer_id <> applicant_id))
);
create table asset.equipment_review_line (
 id uuid primary key, review_id uuid not null references asset.equipment_review(id),
 origin text not null, snapshot jsonb not null, applied_at timestamptz
);
create index equipment_review_applicant on asset.equipment_review(applicant_id,result);
create index equipment_review_source on asset.equipment_review_line(origin,review_id) where applied_at is null;
create index equipment_review_parent on asset.equipment_review_line(review_id);
revoke all on asset.equipment_review,asset.equipment_review_line from public,eam_app;
grant select,insert,update(result,reviewer_id,completed_at,completion_id) on asset.equipment_review to eam_app;
grant select,insert,update(applied_at) on asset.equipment_review_line to eam_app;
