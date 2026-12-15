import assert from 'node:assert/strict';
import { test } from 'node:test';
import { run } from '../ac-coverage.mjs';
import { BASE_CONFIG, makeRepo, messages } from './helpers.mjs';

const doc = 'docs/开发规划/模块设计/P0-合成单据.md';
const java = 'server/src/test/java/a/SyntheticTest.java';
const kotlin = 'app/app/src/test/java/a/SyntheticTest.kt';
const web = 'web/tests/synthetic.spec.ts';
const id = 'AC-DEMO-001';
const config = { ...BASE_CONFIG, acCoverage: { enforcedPrefixes: ['DEMO'] } };
const report = (file, text) => run(makeRepo({ [doc]: `| ${id} | 合成场景 |\n`, [file]: text }, config), { argv: ['--report'] });

test('Java 行注释与块注释不能充当验收测试标题', () => {
  const r = report(java, '// @DisplayName("AC-DEMO-001 行注释")\n/* @DisplayName("AC-DEMO-001 块注释") */');
  assert.match(messages(r).join('\n'), /AC-DEMO-001 没有对应的测试/);
  assert.doesNotMatch(r.notes.join('\n'), /SyntheticTest\.java/);
});

test('Java 文本块里的示例不计作注解，注解字符串内的斜杠不算注释', () => {
  const r = report(java, [
    'String help = """',
    '@DisplayName("AC-DEMO-001 示例")',
    '""";',
    '',
    '@DisplayName("AC-DEMO-001 https://test.invalid/")',
    'void ok() {}',
  ].join('\n'));
  assert.deepEqual(messages(r), []);
  assert.match(r.notes.join('\n'), /SyntheticTest\.java:5/);
  assert.doesNotMatch(r.notes.join('\n'), /SyntheticTest\.java:2/);
});

test('Kotlin 嵌套块注释保持屏蔽，真实注解位置不变', () => {
  const r = report(kotlin, [
    '/* outer',
    '   /* nested */',
    '   @DisplayName("AC-DEMO-001 仍在注释内")',
    '*/',
    '@DisplayName("AC-DEMO-001 实际标题")',
    'fun ok() {}',
  ].join('\n'));
  assert.deepEqual(messages(r), []);
  assert.match(r.notes.join('\n'), /SyntheticTest\.kt:5/);
  assert.doesNotMatch(r.notes.join('\n'), /SyntheticTest\.kt:3/);
});

test('Web 标题线索不冒充测试断言或执行结果', () => {
  const r = report(web, 'test("AC-DEMO-001 合成空用例", () => {});');
  assert.deepEqual(messages(r), []);
  assert.match(r.notes.join('\n'), /synthetic\.spec\.ts:1/);
  assert.match(r.notes.join('\n'), /静态标题线索/);
  assert.match(r.notes.join('\n'), /断言和运行结果未核实/);
});
