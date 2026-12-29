create table spare.substitute (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    item_id uuid not null references spare.side_item, substitute_id uuid not null references spare.side_item,
    mutual boolean not null, active boolean not null default true, operation uuid unique not null, check(item_id<>substitute_id)
);
revoke all on spare.substitute from public, eam_app;
grant select, insert, update on spare.substitute to eam_app;
create unique index ux_substitute_pair on spare.substitute(least(item_id,substitute_id),greatest(item_id,substitute_id)) where active;
create table spare.item_photo (
    id uuid primary key default uuidv7(), created_at timestamptz not null default current_timestamp, created_by uuid,
    updated_at timestamptz not null default current_timestamp, updated_by uuid, version integer not null default 0,
    item_id uuid not null references spare.side_item, file_id uuid unique not null, operation uuid unique not null
);
revoke all on spare.item_photo from public, eam_app;
grant select, insert, update on spare.item_photo to eam_app;
