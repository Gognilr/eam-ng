insert into sys.mod_module(code,name,toggleable,enabled,degradation_note)
values('permit','作业许可',true,false,'按原件逐票核实外部许可，在办冻结，保留历史') on conflict(code) do nothing;
