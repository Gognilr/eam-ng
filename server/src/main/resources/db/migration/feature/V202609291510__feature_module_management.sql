create table sys.mod_module (
    id uuid primary key default uuidv7(),
    code varchar(40) not null,
    name varchar(50) not null,
    parent_code varchar(40),
    toggleable boolean not null default false,
    enabled boolean not null default true,
    degradation_note varchar(500),
    changed_at timestamptz,
    changed_by uuid,
    created_at timestamptz not null default now(),
    created_by uuid,
    updated_at timestamptz,
    updated_by uuid,
    version integer not null default 0,
    constraint ux_mod_module_code unique (code),
    constraint fk_mod_module_parent foreign key (parent_code)
        references sys.mod_module (code) on delete restrict,
    constraint fk_mod_module_changed_by foreign key (changed_by)
        references sys.iam_user (id) on delete restrict,
    constraint fk_mod_module_created_by foreign key (created_by)
        references sys.iam_user (id) on delete restrict,
    constraint fk_mod_module_updated_by foreign key (updated_by)
        references sys.iam_user (id) on delete restrict
);

create table sys.mod_toggle_log (
    id uuid primary key default uuidv7(),
    module_code varchar(40) not null,
    action varchar(8) not null,
    reason varchar(500) not null,
    impact jsonb,
    operator_id uuid not null,
    occurred_at timestamptz not null default now(),
    constraint ck_mod_toggle_log_action check (action in ('ENABLE', 'DISABLE')),
    constraint fk_mod_toggle_log_module foreign key (module_code)
        references sys.mod_module (code) on delete restrict,
    constraint fk_mod_toggle_log_operator foreign key (operator_id)
        references sys.iam_user (id) on delete restrict
);

create index ix_mod_toggle_log_module_occurred
    on sys.mod_toggle_log (module_code, occurred_at desc);
