import assert from 'node:assert/strict';
import { test } from 'node:test';
import { scan } from '../ac-coverage.mjs';

const spec = 'docs/开发规划/模块设计/P0-合成规约.md';
const indexed = (text) => [...scan({
  files: () => [spec],
  read: () => text,
}).defined.keys()];

test('算法名、英文词内和更长数字的片段不算验收场景', () => {
  assert.deepEqual(indexed([
    'HMAC-SHA-256 不属于 AC 场景。',
    'prefixAC-DEMO-001 是英文词内的片段。',
    'AC-DEMO-0021 与 AC-DEMO-003suffix 都不是三位验收编号。',
  ].join('\n')), []);
});

test('表格、Markdown 标注、中文相邻和区间里的正式编号仍可索引', () => {
  assert.deepEqual(indexed([
    '| AC-DEMO-001 | 表格场景 |',
    '详见 `AC-DEMO-002`、__AC-DEMO-003__ 和（AC-DEMO-004）。',
    '请核对AC-DEMO-005号，AC-DEMO-006–AC-DEMO-007。',
  ].join('\n')), [
    'AC-DEMO-001', 'AC-DEMO-002', 'AC-DEMO-003', 'AC-DEMO-004',
    'AC-DEMO-005', 'AC-DEMO-006', 'AC-DEMO-007',
  ]);
});

test('重复引用不改变正式场景的编号或第一处定位', () => {
  const { defined } = scan({
    files: () => [spec],
    read: () => '详见 AC-DEMO-001。\n| AC-DEMO-001 | 引用 |\n',
  });
  assert.deepEqual([...defined], [['AC-DEMO-001', `${spec}:1`]]);
});

const java = 'server/src/test/java/demo/ReceiptTest.java';
const web = 'web/tests/receipt.spec.ts';
const titles = (path, source) => [...scan({
  files: () => [path],
  read: () => source,
}).tested];

test('Java 与 Web 标题中的四位编号、英文后缀不得抵消缺失场景', () => {
  assert.deepEqual(titles(java, '@DisplayName("AC-DEMO-0011")\n@DisplayName("AC-DEMO-002x")'), []);
  assert.deepEqual(titles(web, 'it("AC-DEMO-0019"); test("AC-DEMO-002x");'), []);
});

test('Web 注释和字符串内的示例不算标题，保留原始行号', () => {
  const input = [
    '// test("AC-DEMO-001 被注释", () => {});',
    '/* describe("AC-DEMO-002 示例") */',
    `const demo = 'it("AC-DEMO-003 示例")';`,
    'const tpl = `',
    'test("AC-DEMO-004 示例")`;',
    'it("AC-DEMO-005独立", () => {});',
    "describe('AC-DEMO-006 https://example.invalid/', () => {});",
    'test("AC-DEMO-007");',
  ].join('\r\n');
  assert.deepEqual(titles(web, input), [
    ['AC-DEMO-005', [`${web}:6`]],
    ['AC-DEMO-006', [`${web}:7`]],
    ['AC-DEMO-007', [`${web}:8`]],
  ]);
});
