-- Q-273/Q-280：不伪造人员档案，只有已定义的 SYSTEM 身份允许不绑定人员。
alter table sys.iam_user alter column person_id drop not null;
alter table sys.iam_user add constraint ck_iam_user_person_required
    check (person_id is not null or user_type = 'SYSTEM');

create table sys.iam_initialization (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null,
    created_by uuid not null,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    singleton boolean not null unique check (singleton),
    user_id uuid not null unique references sys.iam_user(id),
    operator_sid varchar(184) not null
);

do $$
begin
    if exists (select 1 from pg_roles where rolname = 'eam_app') then
        revoke all on sys.iam_initialization from eam_app;
        grant select, insert on sys.iam_initialization to eam_app;
    end if;
end
$$;
