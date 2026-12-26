import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { test } from 'node:test';
import { run } from '../layout-check.mjs';
import { makeRepo, messages } from './helpers.mjs';

const ignore = '.gitleaksignore';
const fingerprints = [
  'AC_ORG_004_PersonScopeAndMaskingTest.java:cn-mobile:30',
  'AC_ORG_010_PersonImportTest.java:cn-mobile:50',
].flatMap((entry) => [
  '55361ef51754791e5f8a099fa164963168cb8d26',
  '5e7bcb7fc36a3838af947a44e136893297864abe',
].map((commit) => `${commit}:server/src/test/java/com/plant/eam/org/scenario/${entry}`));
const history = { [ignore]: fingerprints.join('\n') + '\n' };

const OK = {
  ...history,
  'AGENTS.md': 'x',
  'CLAUDE.md': 'x',
  'README.md': 'x',
  'docs/开发规划/14-目录与命名规范.md': 'x',
  'docs/开发规划/模块设计/P1-身份组织与权限.md': 'x',
  'docs/技术验证/spike-01-框架基线.md': 'x',
  'docs/新系统规划/总体方案-v1.md': 'x',
  'server/src/main/java/com/plant/eam/demo/domain/DemoRequest.java': 'class DemoRequest {}',
  'server/src/main/resources/db/migration/demo/V202609271200__demo_request.sql': 'select 1;',
  'server/src/test/java/com/plant/eam/demo/scenario/AC_DEMO_001_CreateAndSubmitTest.java':
    '@DisplayName("AC-DEMO-001 新建并提交")\nclass AC_DEMO_001_CreateAndSubmitTest {}',
  'web/src/composables/use-list.ts': 'export {}',
  'web/src/modules/demo/views/DemoRequestList.vue': '<template/>',
  'tools/checks/run-all': '#!/bin/sh',
  'tools/dev/check-env.ps1': 'x',
};

test('符合规范的仓库通过', () => {
  assert.deepEqual(messages(run(makeRepo(OK))), []);
});

test('Q-681 根目录普通文件中四条历史指纹各一次，顺序不影响校验', () => {
  assert.deepEqual(messages(run(makeRepo({ [ignore]: [...fingerprints].reverse().join('\r\n') }))), []);
});

for (const [label, lines] of [
  ['额外指纹', [...fingerprints, fingerprints[0].replace(':30', ':31')]],
  ['追加重复', [...fingerprints, fingerprints[0]]],
  ['等量重复', [fingerprints[1], ...fingerprints.slice(1)]],
  ['删除一条', fingerprints.slice(1)],
  ['清空', []],
  ['改提交', [fingerprints[0].slice(1), ...fingerprints.slice(1)]],
  ['改文件', [fingerprints[0].replace('org/', 'other/'), ...fingerprints.slice(1)]],
  ['改规则', [fingerprints[0].replace('cn-mobile', 'other'), ...fingerprints.slice(1)]],
  ['改行号', [fingerprints[0].replace(':30', ':31'), ...fingerprints.slice(1)]],
  ['首部空格', [' ' + fingerprints[0], ...fingerprints.slice(1)]],
  ['文件级豁免', [...fingerprints, fingerprints[0].split(':')[1]]],
  ['规则级豁免', [...fingerprints, 'cn-mobile']],
]) {
  test(`Q-681 拒绝${label}`, () => {
    const errors = run(makeRepo({ [ignore]: lines.join('\n') })).errors;
    assert.ok(errors.some((e) => e.file === ignore && e.message.includes('四条历史指纹')));
  });
}

test('Q-681 缺少文件、同名空目录或非空目录均不合格', () => {
  for (const kind of ['missing', 'empty', 'child']) {
    const ctx = makeRepo({});
    const entry = path.join(ctx.root, ignore);
    if (kind !== 'missing') fs.mkdirSync(entry);
    if (kind === 'child') fs.writeFileSync(path.join(entry, 'data'), history[ignore]);
    assert.ok(run(ctx).errors.some((e) => e.file === ignore && e.message.includes('普通文件')), kind);
  }
});

test('Q-681 拒绝符号链接和断链，不读取目标', () => {
  const windows = process.platform === 'win32';
  for (const dangling of [false, true]) {
    const ctx = makeRepo({ 'README.md': history[ignore] });
    const target = path.join(ctx.root, windows ? 'target' : 'README.md');
    if (windows) fs.mkdirSync(target);
    fs.symlinkSync(target, path.join(ctx.root, ignore), windows ? 'junction' : 'file');
    if (dangling) {
      if (windows) fs.rmdirSync(target);
      else fs.unlinkSync(target);
    }
    assert.ok(run(ctx).errors.some((e) => e.file === ignore && e.message.includes('普通文件')));
  }
});

test('Q-681 只登记根文件，不放行其他路径或相似顶层名称', () => {
  for (const file of ['tools/.gitleaksignore', '.gitleaksignore.bak', '.gitleaks.toml']) {
    const ctx = makeRepo({ ...history, [file]: history[ignore] });
    assert.ok(run(ctx).errors.some((e) => e.file === file), file);
  }
});

test('不允许的顶层目录', () => {
  const r = run(makeRepo({ ...OK, 'hgeam/Old.java': 'x' }));
  assert.match(messages(r).join('\n'), /不允许的顶层目录或文件“hgeam”/);
});

test('禁止入库的密钥和本机配置', () => {
  const r = run(makeRepo({ ...OK, 'deploy/ca/server.key': 'k', 'server/application.local.yml': 'x', 'web/.env.production': 'x' }));
  const m = messages(r).join('\n');
  assert.match(m, /deploy\/ca\/server\.key.*禁止入库/);
  assert.match(m, /application\.local\.yml.*禁止入库/);
  assert.match(m, /\.env\.production.*禁止入库/);
});

test('迁移脚本命名和模块目录', () => {
  const r = run(makeRepo({
    ...OK,
    'server/src/main/resources/db/migration/demo/V1__init.sql': 'x',
    'server/src/main/resources/db/migration/demo/V202609271200__maint_order.sql': 'x',
  }));
  const m = messages(r).join('\n');
  assert.match(m, /V1__init\.sql.*迁移脚本应为/);
  assert.match(m, /模块编码“maint”与目录“demo”不一致/);
});

test('文件名：中文路径、Java 类名、Vue 组件、前端 kebab-case、docs 子目录', () => {
  const r = run(makeRepo({
    ...OK,
    'server/src/main/java/com/plant/eam/demo/app/demoService.java': 'x',
    'web/src/modules/demo/views/demo-list.vue': 'x',
    'web/src/utils/formatDate.ts': 'x',
    'tools/dev/说明.txt': 'x',
    'docs/调研/资料.md': 'x',
    'docs/开发规划/新文档.md': 'x',
  }));
  const m = messages(r).join('\n');
  assert.match(m, /demoService\.java.*PascalCase/);
  assert.match(m, /demo-list\.vue.*PascalCase/);
  assert.match(m, /formatDate\.ts.*kebab-case/);
  assert.match(m, /说明\.txt.*含有/);
  assert.match(m, /docs\/调研\/资料\.md.*docs\/ 下只允许/);
  assert.match(m, /新文档\.md.*NN-名称/);
});

test('验收场景测试：类名与 @DisplayName 编号不一致', () => {
  const r = run(makeRepo({
    ...OK,
    'server/src/test/java/com/plant/eam/demo/scenario/AC_DEMO_002_ApproveTest.java': '@DisplayName("AC-DEMO-003 审批")\nclass X {}',
    'server/src/test/java/com/plant/eam/demo/scenario/DemoFlowTest.java': 'class DemoFlowTest {}',
    'server/src/test/java/com/plant/eam/demo/DemoTest.java': '@DisplayName("AC-DEMO-001 x")\nclass DemoTest {}',
  }));
  const m = messages(r).join('\n');
  assert.match(m, /类名对应 AC-DEMO-002，但 @DisplayName 为 AC-DEMO-003/);
  assert.match(m, /DemoFlowTest\.java.*类名应为 AC_/);
  assert.match(m, /DemoTest\.java.*应放在 scenario 包中/);
});

test('超过 5 MB 的文件（白名单除外）', () => {
  const big = Buffer.alloc(5 * 1024 * 1024 + 1);
  const r = run(makeRepo({ ...OK, 'deploy/u8/mock/dump.bin': big, 'web/public/fonts/noto.woff2': big }));
  const m = messages(r);
  assert.equal(m.filter((x) => x.includes('超过 5 MB')).length, 1);
  assert.match(m.join('\n'), /dump\.bin.*超过 5 MB/);
});

test('AGENTS.md 与 CLAUDE.md 不同', () => {
  const r = run(makeRepo({ ...OK, 'CLAUDE.md': 'y' }));
  assert.match(messages(r).join('\n'), /AGENTS\.md 与 CLAUDE\.md 内容不同/);
});

test('Q-398运维手册仅允许既定README索引及编号章', () => {
  assert.deepEqual(messages(run(makeRepo({ ...OK, 'docs/运维手册/README.md': '索引' }))), []);
  const report = run(makeRepo({ ...OK, 'docs/运维手册/notes.md': '未知文档' }));
  assert.ok(report.errors.length > 0);
  assert.ok(messages(report).some((message) => message.includes('文件名不符合规范')));
});

test('Android 场景同名同号且位于测试源集，普通文件仍须 PascalCase', () => {
  const name = 'AC_SYNC_001_RetryTest';
  const relative = 'java/com/plant/eam/app/scenario';
  const file = (set) => 'app/app/src/' + set + '/' + relative + '/' + name + '.kt';
  const source = 'package com.plant.eam.app.scenario\n@DisplayName("AC-SYNC-001 原号")\nclass ' + name + ' {\n  @Test fun retry() {}\n}';
  for (const set of ['test', 'androidTest', 'testDebug']) {
    assert.deepEqual(messages(run(makeRepo({ ...history, [file(set)]: source }))), []);
  }
  for (const [path, body] of [
    [file('main'), source],
    [file('debug'), source],
    [file('testDebugExtra'), source],
    [file('testDebug').replace('/scenario/', '/other/'), source],
    [file('testDebug').replace(name, 'Bad_Test'), source],
    [file('testDebug'), source.replace('app.scenario', 'app.other')],
    [file('testDebug'), source.replace('class ' + name, 'class Wrong')],
    [file('testDebug'), source.replace('AC-SYNC-001', 'AC-SYNC-002')],
    [file('testDebug'), source.replace('@DisplayName', '// @DisplayName')],
    [file('testDebug'), source.replace('@Test', '')],
    [file('testDebug'), source.replace('@Test', '// @Test')],
    [file('testDebug'), source.replace('@Test', 'val fake = "@Test"')],
    [file('test').replace('/scenario/', '/other/'), source],
    [file('test').replace('RetryTest', 'retryTest'), source],
    [file('test').replace(name, 'Bad_Test'), source],
    [file('androidTest'), source.replace('AC-SYNC-001', 'AC-SYNC-002')],
    [file('test'), source.replace('class ' + name, 'class Wrong')],
    [file('test'), source.replace('app.scenario', 'app.other')],
    [file('test'), source.replace('@DisplayName', '// @DisplayName')],
    [file('test'), source.replace('@Test', '// @Test')],
    [file('test'), source.replace('@Test', 'val fake = "@Test"')],
    [file('test'), '/* fake /* nested */\n' + source + '\n*/'],
    [file('test'), 'val fake = """\n' + source + '\n"""'],
  ]) {
    assert.ok(run(makeRepo({ ...history, [path]: body })).errors.some((e) => e.file === path), path + body);
  }
});
