import assert from 'node:assert/strict';
import { test } from 'node:test';
import { run, SCHEMA_DIR, SEED_DIR } from '../seed-consistency.mjs';
import { validate } from '../lib/json-schema.mjs';
import { makeRepo, messages } from './helpers.mjs';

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

const ruleSet = (rows) => JSON.stringify([{ code: 'DEMO_FLOW', content: { hitPolicy: 'FIRST', rows } }]);
const FALLBACK = { seq: 2, condition: { always: true }, outputs: { flowCode: 'DEMO_STD' } };
const good = {
  [`${SEED_DIR}/manifest.json`]: JSON.stringify({ seedVersion: '0.1.0', counts: { rule: 1 } }),
  [`${SEED_DIR}/rule/DEMO_FLOW.json`]: ruleSet([{ seq: 1, condition: { fact: 'amount', op: 'GE', value: 1 }, outputs: {} }, FALLBACK]),
  [`${SCHEMA_DIR}/rule.schema.json`]: RULE_SCHEMA,
};

test('没有默认配置包时通过，并列出待实现的规则', () => {
  const r = run(makeRepo({ 'README.md': 'x' }));
  assert.deepEqual(messages(r), []);
  assert.match(r.notes.join('\n'), /尚未建立/);
});

test('格式、manifest、Schema、兜底行都正确时通过', () => {
  assert.deepEqual(messages(run(makeRepo(good))), []);
});

test('缺少兜底行', () => {
  const r = run(makeRepo({ ...good, [`${SEED_DIR}/rule/DEMO_FLOW.json`]: ruleSet([{ seq: 1, condition: { fact: 'x', op: 'EQ', value: 1 }, outputs: {} }]) }));
  assert.match(messages(r).join('\n'), /最后一行不是兜底行/);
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
