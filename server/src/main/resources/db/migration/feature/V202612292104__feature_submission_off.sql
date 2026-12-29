insert into sys.mod_module(code,name,toggleable,enabled,degradation_note)
values('submission','数据上报',true,false,'仅本机模拟，停用保留水位和回执') on conflict(code) do nothing;
