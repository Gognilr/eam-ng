import assert from 'node:assert/strict';
import { test } from 'node:test';
import { run, SCHEMA_DIR, SEED_DIR } from '../seed-consistency.mjs';
import { validate } from '../lib/json-schema.mjs';
import { JAVA_MAIN, makeRepo, messages } from './helpers.mjs';

test('签名用途必须有策略，默认级别与初始化文档一致', () => {
  const auditSchema = JSON.stringify({ type: 'array', items: { type: 'object' } });
  for (const level of ['REAUTH', 'SESSION']) {
    const repo = makeRepo({
      [`${SEED_DIR}/manifest.json`]: JSON.stringify({ seedVersion: '0.1.0', counts: { audit: 1 } }),
      [`${SEED_DIR}/audit/signature-policies.json`]: JSON.stringify([{ code: 'APPROVE_SIGNED', content: { level, allowSample: false } }]),
      [`${SCHEMA_DIR}/audit.schema.json`]: auditSchema,
      'docs/开发规划/09-初始化数据与默认配置.md': '## 10. 签名策略\n| `APPROVE_SIGNED` | 需要签名 | `REAUTH` | — |\n## 11. 通知',
    });
    const result = run(repo);
    if (level === 'REAUTH') assert.equal(result.errors.length, 0, messages(result));
    else assert.match(messages(result).join('\n'), /签名策略.*级别/);
  }
});

const RULE_SCHEMA = JSON.stringify({
  type: 'array',
  items: {
    type: 'object',
    required: ['code', 'content'],
    properties: {
      code: { type: 'string', pattern: '^[A-Z][A-Z0-9_]*$' },
      content: { type: 'object', required: ['hitPolicy', 'rows'], properties: { hitPolicy: { enum: ['FIRST', 'MERGE', 'COLLECT'] }, rows: { type: 'array', minItems: 1 } } },
    },
  },
});
const APPROVAL_SCHEMA = JSON.stringify({
  type: 'array',
  items: {
    type: 'object',
    required: ['code', 'name', 'content'],
    properties: { code: { type: 'string' }, name: { type: 'string' }, content: { type: 'object' } },
  },
});
const NOTIFY_SCHEMA = JSON.stringify({
  type: 'array',
  items: {
    type: 'object',
    required: ['code', 'content'],
    properties: { code: { type: 'string' }, content: { type: 'object' } },
    anyOf: [
      { properties: { content: { required: ['eventCode'] } } },
      { properties: { content: { required: ['titleTemplate'] } } },
    ],
  },
});

const ruleSet = (rows) => JSON.stringify([{ code: 'DEMO_FLOW', content: { hitPolicy: 'FIRST', rows } }]);
const approvalFlow = (approvers = [{ type: 'FIELD', field: 'approverUserId' }], fallback = [{ type: 'USERS', userIds: ['00000000-0000-4000-8000-000000000001'] }]) => JSON.stringify([
  {
    code: 'DEMO_STD',
    name: '示例流程',
    content: {
      flowCode: 'DEMO_STD',
      docType: 'DEMO_REQ',
      gateCode: 'APPROVAL',
      entryNodeCode: 'review',
      nodes: [{ nodeCode: 'review', approvers, fallback }],
    },
  },
]);
const FALLBACK = { seq: 2, condition: { always: true }, outputs: { flowCode: 'DEMO_STD' } };
const baseRuleType = [
  'package com.plant.eam.demo;',
  'class DemoRuleModule {',
  '  Object rule = new ModuleRuleSetTypeDef("DEMO_FLOW", "示例", null, List.of(),',
  '      List.of(new ModuleRuleOutputDef("flowCode", "审批流", RuleOutputType.FLOW_CODE, true, null, false, null)),',
  '      Set.of(), RuleHitPolicy.FIRST, "demo");',
  '}',
].join('\n');
const good = {
  [`${SEED_DIR}/manifest.json`]: JSON.stringify({ seedVersion: '0.1.0', counts: { rule: 1, approval: 1 } }),
  [`${SEED_DIR}/rule/DEMO_FLOW.json`]: ruleSet([{ seq: 1, condition: { fact: 'amount', op: 'GE', value: 1 }, outputs: {} }, FALLBACK]),
  [`${SEED_DIR}/approval/flows/DEMO_STD.json`]: approvalFlow(),
  [`${SCHEMA_DIR}/rule.schema.json`]: RULE_SCHEMA,
  [`${SCHEMA_DIR}/approval.schema.json`]: APPROVAL_SCHEMA,
  [`${JAVA_MAIN}/demo/DemoModule.java`]: baseRuleType,
};

test('没有默认配置包时通过并提示尚未建立配置包', () => {
  const r = run(makeRepo({ 'README.md': 'x' }));
  assert.deepEqual(messages(r), []);
  assert.match(r.notes.join('\n'), /尚未建立/);
  assert.doesNotMatch(r.notes.join('\n'), /待实现（WP-1\.5）/);
});

test('格式、manifest、Schema、兜底行都正确时通过', () => {
  assert.deepEqual(messages(run(makeRepo(good))), []);
});

test('缺少兜底行', () => {
  const r = run(makeRepo({ ...good, [`${SEED_DIR}/rule/DEMO_FLOW.json`]: ruleSet([{ seq: 1, condition: { fact: 'x', op: 'EQ', value: 1 }, outputs: {} }]) }));
  assert.match(messages(r).join('\n'), /最后一行不是兜底行/);
});

test('规则集输出类型、多值声明、未声明键和兜底必填项必须一致', () => {
  const metadata = baseRuleType.replace(
    'new ModuleRuleOutputDef("flowCode", "审批流", RuleOutputType.FLOW_CODE, true, null, false, null)',
    'new ModuleRuleOutputDef("flowCode", "审批流", RuleOutputType.FLOW_CODE, true, null, false, null), new ModuleRuleOutputDef("reviewers", "审批人", RuleOutputType.PERSON, false, null, true, null)',
  );
  const seed = ruleSet([
    { seq: 1, condition: { fact: 'x', op: 'EQ', value: 1 }, outputs: { flowCode: 42, reviewers: 'person-id', unknown: 'value' } },
    { seq: 2, condition: { always: true }, outputs: {} },
  ]);
  const r = run(makeRepo({
    ...good,
    [`${JAVA_MAIN}/demo/DemoModule.java`]: metadata,
    [`${SEED_DIR}/rule/DEMO_FLOW.json`]: seed,
  }));
  const output = messages(r).join('\n');
  assert.match(output, /输出 flowCode 与声明类型 FLOW_CODE 不符/);
  assert.match(output, /输出 reviewers 与声明类型 PERSON 不符/);
  assert.match(output, /输出键 unknown 未在规则集类型中声明/);
  assert.match(output, /兜底行缺少必填输出 flowCode/);
});

test('多值规则输出必须是符合声明元素类型的数组', () => {
  const metadata = baseRuleType.replace(
    'new ModuleRuleOutputDef("flowCode", "审批流", RuleOutputType.FLOW_CODE, true, null, false, null)',
    'new ModuleRuleOutputDef("flowCode", "审批流", RuleOutputType.FLOW_CODE, true, null, true, null)',
  );
  const seed = ruleSet([
    { seq: 1, condition: { fact: 'x', op: 'EQ', value: 1 }, outputs: {} },
    { seq: 2, condition: { always: true }, outputs: { flowCode: ['DEMO_STD', 3] } },
  ]);
  const r = run(makeRepo({
    ...good,
    [`${JAVA_MAIN}/demo/DemoModule.java`]: metadata,
    [`${SEED_DIR}/rule/DEMO_FLOW.json`]: seed,
  }));
  assert.match(messages(r).join('\n'), /输出 flowCode 与声明类型 FLOW_CODE 不符/);
});

test('JSON 和 APPROVER_SPEC 输出在契约补齐前保持 fail-closed', () => {
  for (const [outputType, expected] of [
    ['JSON', /没有可验证的 JSON Schema（Q-107）/],
    ['APPROVER_SPEC', /结构尚未明确（Q-110）/],
  ]) {
    const metadata = baseRuleType.replace('RuleOutputType.FLOW_CODE', `RuleOutputType.${outputType}`);
    const seed = ruleSet([
      { seq: 1, condition: { fact: 'x', op: 'EQ', value: 1 }, outputs: { flowCode: { example: true } } },
      { seq: 2, condition: { always: true }, outputs: { flowCode: { example: true } } },
    ]);
    const r = run(makeRepo({
      ...good,
      [`${JAVA_MAIN}/demo/DemoModule.java`]: metadata,
      [`${SEED_DIR}/rule/DEMO_FLOW.json`]: seed,
    }));
    assert.match(messages(r).join('\n'), expected);
  }
});

test('manifest 条目数不符、版本号格式错误', () => {
  const r = run(makeRepo({ ...good, [`${SEED_DIR}/manifest.json`]: JSON.stringify({ seedVersion: 'v1', counts: { rule: 3 } }) }));
  const m = messages(r).join('\n');
  assert.match(m, /seedVersion/);
  assert.match(m, /counts\.rule 为 3，实际 1 项/);
});

test('不是数组、编码重复、非法 JSON、缺少 Schema、不符合 Schema', () => {
  const r = run(makeRepo({
    ...good,
    [`${SEED_DIR}/manifest.json`]: JSON.stringify({ seedVersion: '0.1.0', counts: { rule: 3, config: 0 } }),
    [`${SEED_DIR}/rule/DUP.json`]: JSON.stringify([
      { code: 'lower', content: { hitPolicy: 'X', rows: [FALLBACK] } },
      { code: 'lower', content: { hitPolicy: 'FIRST', rows: [FALLBACK] } },
    ]),
    [`${SEED_DIR}/config/dict/BAD.json`]: '{ not json',
    [`${SEED_DIR}/org/org-types.json`]: JSON.stringify({ code: 'X' }),
  }));
  const m = messages(r).join('\n');
  assert.match(m, /编码 lower 重复/);
  assert.match(m, /BAD\.json.*不是合法的 JSON/);
  assert.match(m, /org-types\.json.*ConfigItem 数组/);
  assert.match(m, /DUP\.json.*不符合格式/);
  assert.match(m, /DUP\.json.*取值应为/);
});

test('Schema 使用不支持的关键字时报错', () => {
  assert.match(validate({ type: 'object', oneOf: [] }, {}).join(), /不支持的关键字 oneOf/);
});

const CONFIG_SCHEMA = JSON.stringify({
  type: 'array',
  items: {
    type: 'object',
    required: ['code', 'content'],
    properties: { code: { type: 'string' }, content: { type: 'object' } },
  },
});

const dictionary = (builtin = true) => JSON.stringify([
  {
    code: 'STATUS/ACTIVE',
    name: '启用',
    content: { typeCode: 'STATUS', code: 'ACTIVE', name: '启用', sort: 0, builtin, enabled: true },
  },
]);

const ruleWithStatus = (output = 'ACTIVE') => JSON.stringify([
  {
    code: 'DEMO_FLOW',
    name: '示例规则',
    content: {
      hitPolicy: 'FIRST',
      rows: [
        { seq: 1, condition: { fact: 'status', op: 'eq', value: 'ACTIVE' }, outputs: { result: output } },
        { seq: 2, condition: { always: true }, outputs: { result: 'ACTIVE' } },
      ],
    },
  },
]);

const moduleMetadata = [
  'package com.plant.eam.demo;',
  'class DemoModule {',
  '  Object rule = new ModuleRuleSetTypeDef("DEMO_FLOW", "示例", null,',
  '      List.of(new ModuleRuleFactDef("status", "状态", RuleFactType.DICT, "STATUS", null, null, null)),',
  '      List.of(new ModuleRuleOutputDef("result", "结果", RuleOutputType.DICT, true, "STATUS", false, null)),',
  '      Set.of(), RuleHitPolicy.FIRST, "demo");',
  '  Object doc = new ModuleDocTypeDef("DEMO_REQ", "示例单据", "demo", "demo.request", List.of(), null, null, "DEMO_REQ", List.of(), "/demo/{id}");',
  '}',
].join('\n');
const ruleMetadata = moduleMetadata.replace(/  Object doc = .*\n/, '');

const schemaFiles = {
  [`${SCHEMA_DIR}/rule.schema.json`]: RULE_SCHEMA,
  [`${SCHEMA_DIR}/config.schema.json`]: CONFIG_SCHEMA,
};

test('规则事实和输出声明的字典类型必须存在', () => {
  const r = run(makeRepo({
    ...good,
    ...schemaFiles,
    [`${JAVA_MAIN}/demo/DemoModule.java`]: ruleMetadata,
  }));
  assert.match(messages(r).join('\n'), /字典类型 STATUS 不在默认配置包中/);
});

test('规则集字典值必须有默认项，代码固定引用必须是内置项', () => {
  const r = run(makeRepo({
    ...good,
    ...schemaFiles,
    [`${SEED_DIR}/manifest.json`]: JSON.stringify({ seedVersion: '0.1.0', counts: { rule: 1, approval: 1, config: 1 } }),
    [`${SEED_DIR}/rule/DEMO_FLOW.json`]: ruleWithStatus('UNKNOWN'),
    [`${SEED_DIR}/config/dict/STATUS.json`]: dictionary(false),
    [`${SEED_DIR}/config/params.json`]: JSON.stringify([]),
    [`${JAVA_MAIN}/demo/DemoModule.java`]: `${ruleMetadata}\nclass DictionaryUse { Object value = dictionaryApi.item("STATUS", "ACTIVE"); }`,
  }));
  const output = messages(r).join('\n');
  assert.match(output, /规则集 DEMO_FLOW 的输出 result 引用的字典项 STATUS\/UNKNOWN/);
  assert.match(output, /代码固定引用的内置字典项 STATUS\/ACTIVE 不存在或未标记 builtin/);
});

test('模块声明的字典类型和内置项满足引用检查', () => {
  const metadata = [
    'package com.plant.eam.demo;',
    'class DemoModule {',
    '  Object dictionary = new ModuleDictionaryTypeDef("STATUS", "状态", false, true, null,',
    '      List.of(new ModuleDictionaryItemDef("ACTIVE", "启用", null, 0, null, Map.of(), null)));',
    '  Object rule = new ModuleRuleSetTypeDef("DEMO_FLOW", "示例", null,',
    '      List.of(new ModuleRuleFactDef("status", "状态", RuleFactType.DICT, "STATUS", null, null, null)),',
    '      List.of(new ModuleRuleOutputDef("result", "结果", RuleOutputType.DICT, true, "STATUS", false, null)),',
    '      Set.of(), RuleHitPolicy.FIRST, "demo");',
    '  Object use = dictionaryApi.item("STATUS", "ACTIVE");',
    '}',
  ].join('\n');
  const r = run(makeRepo({
    ...good,
    ...schemaFiles,
    [`${SEED_DIR}/manifest.json`]: JSON.stringify({ seedVersion: '0.1.0', counts: { rule: 1, approval: 1 } }),
    [`${SEED_DIR}/rule/DEMO_FLOW.json`]: ruleWithStatus(),
    [`${JAVA_MAIN}/demo/DemoModule.java`]: metadata,
  }));
  assert.deepEqual(messages(r), []);
});

test('单据类型声明的默认编码规则必须在配置包中', () => {
  const r = run(makeRepo({
    ...good,
    ...schemaFiles,
    [`${JAVA_MAIN}/demo/DemoModule.java`]: moduleMetadata,
  }));
  assert.match(messages(r).join('\n'), /单据类型 DEMO_REQ 引用的编码规则 DEMO_REQ 不在默认配置/);
});

test('规则集 FLOW_CODE 输出必须引用已登记审批流', () => {
  const seed = ruleSet([
    { seq: 1, condition: { always: true }, outputs: { flowCode: 'DEMO_NOT_REGISTERED' } },
  ]);
  const r = run(makeRepo({ ...good, [`${SEED_DIR}/rule/DEMO_FLOW.json`]: seed }));
  assert.match(messages(r).join('\n'), /输出 flowCode 引用的审批流 DEMO_NOT_REGISTERED 不存在/);
});

test('审批流必须登记兜底策略并引用存在的组织目录项', () => {
  const r = run(makeRepo({
    ...good,
    [`${SEED_DIR}/approval/flows/DEMO_STD.json`]: approvalFlow([
      { type: 'TERRITORY_DUTY', orgField: 'ownerOrgId', orgType: 'MISSING_TYPE', dutyCode: 'MISSING_DUTY' },
    ], []),
  }));
  const output = messages(r).join('\n');
  assert.match(output, /没有兜底审批人策略/);
  assert.match(output, /组织类型 MISSING_TYPE 不存在/);
  assert.match(output, /职务 MISSING_DUTY 不存在/);
});

test('默认通知规则只能引用模块清单已声明的事件', () => {
  const fixture = {
    ...good,
    [`${SEED_DIR}/manifest.json`]: JSON.stringify({ seedVersion: '0.1.0', counts: { rule: 1, approval: 1, notify: 2 } }),
    [`${SEED_DIR}/notify/rules.json`]: JSON.stringify([
      { code: 'DEMO_NOTIFY', content: { eventCode: 'demo.request.created' } },
    ]),
    [`${SEED_DIR}/notify/templates/demo.request.created.json`]: JSON.stringify([
      { code: 'demo.request.created', content: { titleTemplate: '示例通知' } },
    ]),
    [`${SCHEMA_DIR}/notify.schema.json`]: NOTIFY_SCHEMA,
    [`${JAVA_MAIN}/demo/DemoEvents.java`]: [
      'package com.plant.eam.demo;',
      'class DemoEvents {',
      '  Object event = new ModuleNotifyEventDef("demo.request.created", NotifyCategory.RESULT, List.of(), null, false);',
      '}',
    ].join('\n'),
  };
  assert.deepEqual(messages(run(makeRepo(fixture))), []);

  const invalid = {
    ...fixture,
    [`${SEED_DIR}/notify/rules.json`]: JSON.stringify([
      { code: 'DEMO_NOTIFY', content: { eventCode: 'demo.request.missing' } },
    ]),
  };
  assert.match(messages(run(makeRepo(invalid))).join('\n'), /通知规则 DEMO_NOTIFY 的事件编码 demo\.request\.missing 不在模块清单声明中/);
});

test('Config Schema 的 anyOf 可校验多个配置格式', () => {
  const schema = { anyOf: [{ type: 'string' }, { type: 'object', required: ['code'] }] };
  assert.deepEqual(validate(schema, { code: 'A' }), []);
  assert.match(validate(schema, 1).join(), /anyOf 声明的任何格式/);
});

test('Q-415 引导种子专用格式、声明与计数，拒绝越界或重复权限', () => {
  const schema = { type: 'object', required: ['roleCode', 'permissions'], additionalProperties: false,
    properties: { roleCode: { const: 'SYS_ADMIN' }, permissions: { type: 'array', minItems: 1,
      items: { type: 'string', pattern: '^[a-z]+:[a-z-]+:[a-z-]+$' } } } };
  const bootstrap = { roleCode: 'SYS_ADMIN', permissions: ['sys:user:edit'] };
  const fixture = {
    ...good,
    [`${SEED_DIR}/manifest.json`]: JSON.stringify({ seedVersion: '0.1.0', counts: { rule: 1, approval: 1, authz: 1 } }),
    [`${SCHEMA_DIR}/initial-administrator.schema.json`]: JSON.stringify(schema),
    [`${SEED_DIR}/authz/initial-administrator.json`]: JSON.stringify(bootstrap),
    [`${JAVA_MAIN}/iam/IamModuleDescriptor.java`]: 'new ModulePermissionDef("sys:user:edit", "iam", "账号", "ACTION", null, 0)',
    [`${JAVA_MAIN}/maint/MaintModuleDescriptor.java`]: 'new ModulePermissionDef("maint:order:edit", "maint", "工单", "ACTION", null, 0)',
  };
  assert.deepEqual(messages(run(makeRepo(fixture))), []);
  assert.deepEqual(messages(run(makeRepo({ ...fixture,
    [`${SEED_DIR}/authz/initial-administrator.json`]: JSON.stringify({ ...bootstrap, permissions: ['ops:health:view'] }),
    [`${JAVA_MAIN}/ops/OpsModuleDescriptor.java`]: 'permission("ops:health:view", "健康"); new ModulePermissionDef(code, "ops", name, "ACTION", null, 0)',
  }))), []);
  for (const invalid of [
    { roleCode: 'OTHER', permissions: ['sys:user:edit'] },
    { ...bootstrap, permissions: [] },
    { ...bootstrap, permissions: ['sys:user:edit', 'sys:user:edit'] },
    { ...bootstrap, permissions: ['*'] },
    { ...bootstrap, permissions: ['sys:user:missing'] },
    { ...bootstrap, permissions: ['maint:order:edit'] },
    { ...bootstrap, extra: true },
  ]) {
    assert.ok(run(makeRepo({ ...fixture, [`${SEED_DIR}/authz/initial-administrator.json`]: JSON.stringify(invalid) })).errors.length > 0, JSON.stringify(invalid));
  }
  assert.match(messages(run(makeRepo({ ...fixture, [`${SEED_DIR}/authz/other.json`]: JSON.stringify(bootstrap) }))).join('\n'), /ConfigItem 数组/);
  const noSchema = { ...fixture };
  delete noSchema[`${SCHEMA_DIR}/initial-administrator.schema.json`];
  assert.match(messages(run(makeRepo(noSchema))).join('\n'), /Schema/);
});