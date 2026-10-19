-- WP-2.4/Q-553：B01第3.3/9节评估历史；评分优先级及精度不在持久化层推断。
create table asset.criticality_assessment (
    id uuid primary key default uuidv7(),
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    equipment_id uuid not null,
    s_score smallint not null,
    e_score smallint not null,
    p_score smallint not null,
    m_score smallint not null,
    f_score smallint not null,
    weighted_score numeric(5,2) not null,
    result_level char(1) not null,
    basis varchar(300) not null,
    model_snapshot jsonb not null,
    assessor_id uuid not null,
    assessed_at timestamptz not null,
    remark varchar(300),
    constraint fk_criticality_assessment_equipment foreign key(equipment_id) references asset.equipment(id) on delete restrict,
    constraint ck_criticality_assessment_level check (result_level in ('A','B','C')),
    constraint ck_criticality_assessment_snapshot check (jsonb_typeof(model_snapshot)='object')
);
create index ix_criticality_assessment_equipment_assessed_at
    on asset.criticality_assessment(equipment_id, assessed_at desc);
revoke all on asset.criticality_assessment from public;
do $$
begin
    if exists(select 1 from pg_roles where rolname = 'eam_app') then
        revoke all on asset.criticality_assessment from eam_app;
        grant select, insert on asset.criticality_assessment to eam_app;
    end if;
end;
$$;
