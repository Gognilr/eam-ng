-- B08 §3.2–3.7。保留原初报和原号回执。
alter table hazard.intake_action alter column created_by drop not null,
    add constraint ck_intake_actor check (
        (action in ('approval','work-return') and created_by is null and device_id is null)
        or (action not in ('approval','work-return') and created_by is not null)
    );
create table hazard.ext_inspection (
    id uuid primary key default uuidv7(), created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0, visit jsonb not null, status varchar(16) not null default 'OPEN',feedback jsonb,feedback_at timestamptz
);
alter table hazard.hazard drop constraint hazard_status_check,
    add constraint hazard_status_check check(status in ('DRAFT','PENDING_VERIFY','NOT_HAZARD','DUPLICATE',
    'PENDING_RECTIFY','PENDING_MAJOR_CONFIRM','PENDING_PLAN','PLAN_APPROVAL','RECTIFYING','PENDING_ACCEPT','PENDING_EVALUATION','CLOSED')),
    add column ext_id uuid references hazard.ext_inspection,add column major boolean not null default false,
    add column supervised boolean not null default false,add column approval_id uuid unique,
    add column approval_version integer,add column temp_at timestamptz,add column temp_note text,
    add column target_type text,add column target_id uuid,add column target_version integer,
    add column after_ids uuid[] not null default '{}',add column finished_at timestamptz,add column closed_at timestamptz,
    add column act_rating text,add column act_points numeric(12,2) not null default 0,
    add column bonus_eligible boolean not null default false;
create index ix_hazard_ext on hazard.hazard(ext_id);
create index ix_hazard_due on hazard.hazard(status,due_at);
create index ix_hazard_assigned on hazard.hazard(resp_person_id,status);
create unique index ux_hazard_target on hazard.hazard(target_type,target_id) where target_id is not null;
create table hazard.governance_log (
    id uuid primary key default uuidv7(), created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0, hazard_id uuid not null references hazard.hazard, doc_version integer not null, note text,files uuid[] not null,
    evidence jsonb not null, signature_id uuid unique, signed_content jsonb, unique(hazard_id,doc_version)
);
create table hazard.hazard_person (
    id uuid primary key default uuidv7(), created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0, hazard_id uuid not null references hazard.hazard,person_id uuid not null,company_id uuid,
    behavior_code varchar(40) not null,points integer not null,reversed boolean not null default false,
    unique(hazard_id,person_id,behavior_code)
);
create table hazard.deadline_notice (
    id uuid primary key default uuidv7(), created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0, hazard_id uuid not null references hazard.hazard,due_at timestamptz not null,recipient uuid not null,
    kind text not null,unique(hazard_id,due_at,recipient,kind)
);
create table hazard.major_criteria (
    id uuid primary key default uuidv7(), created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0, code varchar(40) unique not null,content text not null,standard_version text not null,enabled boolean not null
);
create table hazard.act_point (
    id uuid primary key default uuidv7(), created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0, hazard_id uuid not null references hazard.hazard,user_id uuid not null,
    doc_version integer not null,reason text not null,points numeric(12,2) not null,period varchar(7) not null,
    unique(hazard_id,doc_version,reason)
);
create unique index ux_act_major on hazard.act_point(hazard_id) where reason='MAJOR_BONUS';
create index ix_act_points on hazard.act_point(user_id,period);
create table hazard.act_ranking (
    id uuid primary key default uuidv7(), created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0, period varchar(7) not null,rows jsonb not null,unique(period)
);
create table hazard.risk_method (
    id uuid primary key default uuidv7(), created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0, code varchar(40) unique not null,definition jsonb not null
);
create table hazard.risk_object (
    id uuid primary key default uuidv7(), created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0, code varchar(40) unique not null,owner_org_id uuid not null,definition jsonb not null
);
create table hazard.risk_unit (
    id uuid primary key default uuidv7(), created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0, object_id uuid not null references hazard.risk_object,name text not null,unique(object_id,name)
);
create table hazard.risk_event (
    id uuid primary key default uuidv7(), created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0, unit_id uuid not null references hazard.risk_unit,name text not null,score numeric not null,
    grade integer not null check(grade between 0 and 3),method jsonb not null,assessment jsonb not null,
    unique(unit_id,name)
);
create table hazard.risk_measure (
    id uuid primary key default uuidv7(), created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0, event_id uuid not null references hazard.risk_event,detail jsonb not null,plan_id uuid unique,plan jsonb
);
create table hazard.risk_map (
    id uuid primary key default uuidv7(), created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0, owner_org_id uuid unique not null,definition jsonb not null
);
create table hazard.operation (
    id uuid primary key default uuidv7(), created_at timestamptz not null default now(), created_by uuid,
    updated_at timestamptz, updated_by uuid, version integer not null default 0, op uuid unique not null,binding varchar(64) not null,subject uuid not null
);
revoke all on hazard.ext_inspection from public;
grant select,insert,update on hazard.ext_inspection to eam_app;
revoke all on hazard.governance_log from public;
grant select,insert on hazard.governance_log to eam_app;
revoke all on hazard.hazard_person from public;
grant select,insert,update on hazard.hazard_person to eam_app;
revoke all on hazard.deadline_notice from public;
grant select,insert on hazard.deadline_notice to eam_app;
revoke all on hazard.major_criteria from public;
grant select,insert,update on hazard.major_criteria to eam_app;
revoke all on hazard.act_point from public;
grant select,insert on hazard.act_point to eam_app;
revoke all on hazard.act_ranking from public;
grant select,insert on hazard.act_ranking to eam_app;
revoke all on hazard.risk_method from public;
grant select,insert,update on hazard.risk_method to eam_app;
revoke all on hazard.risk_object from public;
grant select,insert on hazard.risk_object to eam_app;
revoke all on hazard.risk_unit from public;
grant select,insert on hazard.risk_unit to eam_app;
revoke all on hazard.risk_event from public;
grant select,insert on hazard.risk_event to eam_app;
revoke all on hazard.risk_measure from public;
grant select,insert,update on hazard.risk_measure to eam_app;
revoke all on hazard.risk_map from public;
grant select,insert,update on hazard.risk_map to eam_app;
revoke all on hazard.operation from public;
grant select,insert on hazard.operation to eam_app;

-- 09 §15.3 要点供对照，未核对标准原件不得作为判定原文启用。
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-01','主要负责人和安全生产管理人员未依法经考核合格','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-02','特种作业人员未持证上岗','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-03','涉及“两重点一重大”的装置、储存设施外部安全防护距离不符合国家标准','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-04','涉及重点监管危险化工工艺的装置未实现自动化控制，或紧急停车系统未投用','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-05','一级、二级重大危险源罐区未实现紧急切断；涉及毒性气体、液化气体、剧毒液体的未配备独立的安全仪表系统','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-06','全压力式液化烃储罐未按国家标准设置注水措施','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-07','液化烃、液氨、液氯等液化气体充装未使用万向管道充装系统','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-08','光气、氯气等剧毒气体及硫化氢气体管道穿越厂区外的公共区域','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-09','地区架空电力线路穿越生产区且不符合国家标准','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-10','在役化工装置未经正规设计且未进行安全设计诊断','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-11','使用淘汰落后安全技术工艺、设备目录列出的工艺、设备','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-12','可燃和有毒气体泄漏场所未按标准设置检测报警装置；爆炸危险场所未按标准使用防爆电气设备','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-13','控制室或机柜间面向有火灾、爆炸危险装置一侧不满足防火防爆要求','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-14','生产装置未按标准设置双重电源供电，自动化控制系统未设置不间断电源','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-15','安全阀、爆破片等安全附件未正常投用','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-16','未建立全员安全生产责任制，或未制定实施隐患排查治理制度','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-17','未制定操作规程和工艺控制指标','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-18','未按标准制定动火、进入受限空间等特殊作业管理制度，或制度未有效执行','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-19','新工艺未经小试、中试、工业化试验直接工业化生产；新建装置未制定试生产方案投料开车；精细化工未开展反应安全风险评估','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.major_criteria(code,content,standard_version,enabled) values('MC-20','未按标准分区分类储存危险化学品，超量、超品种储存，或禁配物质混放混存','安监总管三〔2017〕121 号（要点待核）',false);
insert into hazard.risk_method(code,definition) values('LEC','{"code":"LEC","name":"LEC 法","factors":["可能性","暴露频繁程度","后果严重程度"],"choices":[[10,6,3,1,0.5,0.2,0.1],[10,6,3,2,1,0.5],[100,40,15,7,3,1]],"matrix":null,"limits":[70,160,320],"enabled":true,"version":0}');
insert into hazard.risk_method(code,definition) values('MATRIX_5X5','{"code":"MATRIX_5X5","name":"风险矩阵法","factors":["可能性","严重性"],"choices":[[1,2,3,4,5],[1,2,3,4,5]],"matrix":[[1,2,3,4,5],[2,4,6,8,10],[3,6,9,12,15],[4,8,12,16,20],[5,10,15,20,25]],"limits":[8,12,16],"enabled":true,"version":0}');
