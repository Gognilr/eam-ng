import assert from 'node:assert/strict';
import { test } from 'node:test';
import { run } from '../datascope-jdbc.mjs';
import { JAVA_MAIN, makeRepo, messages } from './helpers.mjs';

const MIGRATION = 'server/src/main/resources/db/migration/asset/V202601010000__asset_demo.sql';
const TABLE = `${MIGRATION}`;
const SERVICE = `${JAVA_MAIN}/asset/app/DemoService.java`;

const migration = (columns) => `create table asset.demo_doc (\n    id uuid primary key,\n${columns}\n);`;

test('范围主体表上的查询带范围调用时通过', () => {
  const r = run(
    makeRepo({
      [TABLE]: migration('    owner_org_id uuid'),
      [SERVICE]: 'class DemoService { void list() { scopes.scopeOf(actor, "DEMO", false); jdbc.query("select * from asset.demo_doc"); } }',
    }),
  );
  assert.deepEqual(messages(r), []);
  assert.match(r.notes.join('\n'), /范围主体表 1 个.*其中 0 个/);
});

test('既无范围调用也无声明时在 note 中列出，strict 下报错', () => {
  const repo = makeRepo({
    [TABLE]: migration('    owner_org_id uuid'),
    [SERVICE]: 'class DemoService { void list() { jdbc.query("select * from asset.demo_doc"); } }',
  });
  const relaxed = run(repo);
  assert.deepEqual(messages(relaxed), []);
  assert.match(relaxed.notes.join('\n'), /DemoService\.java/);

  const strict = run(repo, { argv: ['--strict'] });
  assert.match(messages(strict).join('\n'), /既无范围调用也无 @NoDataScope 声明/);
});

test('@NoDataScope(reason) 声明视为已处理', () => {
  const r = run(
    makeRepo({
      [TABLE]: migration('    owner_org_id uuid'),
      [SERVICE]: '@NoDataScope(reason = "内部助手")\nclass DemoService { void list() { jdbc.query("select * from asset.demo_doc"); } }',
    }),
    { argv: ['--strict'] },
  );
  assert.deepEqual(messages(r), []);
});

test('专业与领域双列同样视为范围主体表', () => {
  const r = run(
    makeRepo({
      [TABLE]: migration('    specialty_code varchar(32),\n    domain_code varchar(32)'),
      [SERVICE]: 'class DemoService { void list() { jdbc.query("select * from asset.demo_doc"); } }',
    }),
    { argv: ['--strict'] },
  );
  assert.equal(r.errors.length, 1);
});

test('sys 平台表与无归属列的表不纳入检查', () => {
  const r = run(
    makeRepo({
      [TABLE]: 'create table sys.demo_param (\n    owner_org_id uuid\n);\ncreate table asset.demo_plain (\n    id uuid\n);',
      [SERVICE]: 'class DemoService { void list() { jdbc.query("select * from sys.demo_param"); jdbc.query("select * from asset.demo_plain"); } }',
    }),
    { argv: ['--strict'] },
  );
  assert.deepEqual(messages(r), []);
});

test('没有迁移脚本时跳过', () => {
  const r = run(makeRepo({ [SERVICE]: 'class DemoService {}' }));
  assert.deepEqual(messages(r), []);
  assert.match(r.notes.join('\n'), /未找到迁移脚本/);
});
