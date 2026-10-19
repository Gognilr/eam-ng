import assert from 'node:assert/strict';
import { test } from 'node:test';
import { run } from '../ac-coverage.mjs';
import { BASE_CONFIG, makeRepo, messages } from './helpers.mjs';

const DOC = 'docs/开发规划/模块设计/D01-示例.md';
const DOCS = {
  [DOC]: '| AC-DEMO-001 | 新建 |\n| AC-DEMO-002 | 审批 |\n| AC-MAINT-001 | 其他模块 |\n',
};
const test1 = 'server/src/test/java/com/plant/eam/demo/scenario/AC_DEMO_001_CreateTest.java';
const test2 = 'server/src/test/java/com/plant/eam/demo/scenario/AC_DEMO_002_ApproveTest.java';
const enforce = (p) => ({ ...BASE_CONFIG, acCoverage: { enforcedPrefixes: p } });

test('强制前缀的场景全部有测试时通过；未强制的只报告', () => {
  const r = run(makeRepo({
    ...DOCS,
    [test1]: '@DisplayName("AC-DEMO-001 新建")',
    [test2]: '@DisplayName("AC-DEMO-002 审批")',
  }, enforce(['DEMO'])));
  assert.deepEqual(messages(r), []);
  assert.match(r.notes.join('\n'), /DEMO 2\/2（强制）.*MAINT 0\/1/);
});

test('识别 Web 验收场景标题', () => {
  const webTest = 'web/tests/AC_DEMO_003_Request.spec.ts';
  const r = run(makeRepo({
    ...DOCS,
    [webTest]: 'describe("AC-DEMO-001 Web 演示", () => {});',
    [test2]: '@DisplayName("AC-DEMO-002 审批")',
  }, enforce(['DEMO'])));
  assert.deepEqual(messages(r), []);
  assert.match(r.notes.join('\n'), /DEMO 2\/2（强制）/);
});

test('Web 验收测试引用不存在的场景', () => {
  const webTest = 'web/tests/AC_DEMO_003_Request.spec.ts';
  const r = run(makeRepo({ ...DOCS, [webTest]: 'it("AC-DEMO-009 不存在", () => {});' }));
  assert.match(messages(r).join('\n'), /AC-DEMO-009 不在任何模块设计文件中/);
});

test('强制前缀的场景缺少测试', () => {
  const r = run(makeRepo({ ...DOCS, [test1]: '@DisplayName("AC-DEMO-001 新建")' }, enforce(['DEMO'])));
  assert.match(messages(r).join('\n'), /D01-示例\.md:2 AC-DEMO-002 没有对应的测试/);
});

test('测试引用了不存在的场景', () => {
  const r = run(makeRepo({ ...DOCS, [test1]: '@DisplayName("AC-DEMO-009 不存在")' }));
  assert.match(messages(r).join('\n'), /AC-DEMO-009 不在任何模块设计文件中/);
});

test('强制的前缀在文档中没有场景', () => {
  const r = run(makeRepo({ ...DOCS }, enforce(['IAM'])));
  assert.match(messages(r).join('\n'), /强制覆盖的前缀 IAM/);
});
