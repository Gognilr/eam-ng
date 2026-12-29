alter table contractor.violation add column reversed_at timestamptz,add column reversed_by uuid,
    add column behavior_code text,add column hazard_level text,add column score_rule_id uuid;
