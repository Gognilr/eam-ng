import assert from 'node:assert/strict';
import { test } from 'node:test';
import { run } from '../hardcode-check.mjs';
import { JAVA_MAIN, makeRepo, messages } from './helpers.mjs';

const SEED_ORG = JSON.stringify([{ code: 'WS_COKING', content: { name: '焦化车间' } }]);
const SEED_ROLE = JSON.stringify([{ code: 'EQUIP_ENGINEER', name: '设备专业工程师', content: {} }]);
const FIXTURE_PEOPLE = JSON.stringify({ persons: [{ personNo: 'P001', name: '刘班长' }] });

const base = {
  'server/src/main/resources/db/seed/default/org/org-types.json': SEED_ORG,
  'server/src/main/resources/db/seed/default/authz/role-templates.json': SEED_ROLE,
  'server/src/test/resources/fixtures/plant/persons.json': FIXTURE_PEOPLE,
};

test('干净的代码通过；0、1、-1 和带豁免标记的技术常量允许', () => {
  const r = run(makeRepo({
    ...base,
    [`${JAVA_MAIN}/demo/app/Svc.java`]: [
      'class Svc {',
      '  // 焦化车间 出现在注释中不算',
      '  boolean a(int n) { return n > 0 && n != -1 && list.size() >= 1; }',
      '  OffsetDateTime t() { return OffsetDateTime.now(clock); }',
      '  int size(int s) { return s > 500 ? 500 : s; } // hardcode-ok: 分页上限（04 第 6 节）',
      '  String m = "费用超过 5000";',
      '}',
    ].join('\n'),
  }));
  assert.deepEqual(messages(r), []);
});

test('代码中出现组织、角色、人员名称', () => {
  const r = run(makeRepo({
    ...base,
    [`${JAVA_MAIN}/demo/app/Svc.java`]: 'class Svc { String a = "焦化车间"; String b = "请设备专业工程师审批"; }',
    'web/src/modules/demo/views/DemoRequestList.vue': '<template><span>刘班长</span></template>',
  }));
  const m = messages(r).join('\n');
  assert.match(m, /Svc\.java:1 .*“焦化车间”/);
  assert.match(m, /Svc\.java:1 .*“设备专业工程师”/);
  assert.match(m, /DemoRequestList\.vue:1 .*“刘班长”/);
});

test('比较运算中的数字字面量', () => {
  const r = run(makeRepo({
    [`${JAVA_MAIN}/demo/domain/Policy.java`]: [
      'class Policy {',
      '  boolean large(double cost) { return cost >= 5000; }',
      '  boolean late(long days) { return 3 < days; }',
      '  boolean big(BigDecimal a) { return a.compareTo(new BigDecimal("10000")) > 0; }',
      '}',
    ].join('\n'),
    'web/src/utils/sla.ts': 'export const late = (h: number) => h > 24;\n',
  }));
  const m = messages(r).join('\n');
  assert.match(m, /Policy\.java:2 .*数字 5000/);
  assert.match(m, /Policy\.java:3 .*数字 3/);
  assert.match(m, /Policy\.java:4 .*金额比较中直接使用数字 10000/);
  assert.match(m, /sla\.ts:1 .*数字 24/);
});

test('后端直接取系统时间', () => {
  const r = run(makeRepo({
    [`${JAVA_MAIN}/demo/app/Svc.java`]: 'class Svc {\n  Object a = LocalDateTime.now();\n  Object b = new Date();\n  Object c = LocalDate.now( );\n}',
  }));
  const m = messages(r).join('\n');
  assert.match(m, /Svc\.java:2 .*LocalDateTime\.now\(\)/);
  assert.match(m, /Svc\.java:3 .*new Date\(\)/);
  assert.match(m, /Svc\.java:4 .*LocalDate\.now/);
});
