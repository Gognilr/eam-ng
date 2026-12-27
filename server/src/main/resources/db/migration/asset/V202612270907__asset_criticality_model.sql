-- WP-2.6 / AC-ASSET-006：登记设备关键性评估模型，保留同码定制配置。
insert into sys.cfg_param (code, module_code, name, value_type, default_value, description)
values ('asset.criticality.model', 'asset', '设备关键性评估模型', 'JSON', '{"allowedScores":[1,3,5],"weights":{"s":0.3,"e":0.2,"p":0.3,"m":0.1,"f":0.1},"aThreshold":3.5,"bThreshold":2.5,"directS":5,"directE":5}', '主数据标准第 10 节，按本次评估的模型定级，不自动重评存量')
on conflict (code) do nothing;
