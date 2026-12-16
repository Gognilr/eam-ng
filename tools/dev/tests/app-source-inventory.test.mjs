import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { execFileSync, spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { inspectSource, compareCopy, compareTrees, parseTree, summarize } from '../app-source-inventory.mjs';

// 临时仓库绝不继承父进程的 GIT_DIR、索引或对象目录。
const env = Object.fromEntries(Object.entries(process.env).filter(([key]) => !/^GIT_/i.test(key)));
env.GIT_CONFIG_GLOBAL = process.platform === 'win32' ? 'NUL' : '/dev/null';
env.GIT_CONFIG_NOSYSTEM = '1';
const script = fileURLToPath(new URL('../app-source-inventory.mjs', import.meta.url));
const id = 'b'.repeat(32);
const contents = 'class Demo\n';
const hash = createHash('sha1').update('blob ' + Buffer.byteLength(contents) + '\0' + contents).digest('hex');
const tree = (path, mode = '100644') => parseTree(mode + ' blob ' + hash + '\tapp/' + path + '\0');
const sample = tree('Demo.kt');

function temp(t) {
  const root = mkdtempSync(join(tmpdir(), 'eam-inventory-'));
  t.after(() => rmSync(root, { force: true, recursive: true }));
  return root;
}

test('占位或残缺工程不能当主 App，入口和源码必须齐备', () => {
  assert.equal(summarize(tree('.gitkeep')).app, 'placeholder');
  assert.equal(summarize(sample).app, 'incomplete');
  const files = new Map(['gradlew', 'gradlew.bat', 'settings.gradle.kts', 'app/build.gradle.kts',
    'app/src/main/AndroidManifest.xml', 'app/src/main/java/sample/Demo.kt']
    .map(name => [name, hash]));
  assert.equal(summarize(files).app, 'markers-present');
  assert.equal(summarize(new Map()).app, 'absent');
});

test('同路径改动、新增、删除独立计数，不输出文件名', () => {
  const head = new Map([['Demo.kt', '0'.repeat(40)], ['New.kt', hash]]);
  assert.deepEqual(compareTrees(sample, head), { added: 1, removed: 0, changed: 1, same: 0 });
  assert.deepEqual(compareTrees(sample, tree('.gitkeep')), { added: 1, removed: 1, changed: 0, same: 0 });
});

test('拒绝链接、路径跳转、非工程路径、忽略大小写冲突和非法副本标识', () => {
  assert.throws(() => tree('target', '120000'));
  for (const name of ['../other', 'folder/./a', 'x:y', 'folder\\file', 'local.properties']) {
    assert.throws(() => tree(name));
  }
  assert.throws(() => parseTree('100644 blob ' + hash + '\tother/x\0'));
  assert.throws(() => parseTree(['A.kt', 'a.kt'].map(s => '100644 blob ' + hash + '\tapp/' + s + '\0').join('')));
  assert.throws(() => compareCopy('.', '../escape', sample));
});

test('审核副本按 Git 原始 blob 核对，额外文件不读，变化、缺失与目录不混淆', t => {
  const root = temp(t);
  const reviewed = join(root, '.tools/dev/wp117-preserved-source-review-' + id + '/source/app');
  mkdirSync(reviewed, { recursive: true });
  writeFileSync(join(reviewed, 'local.properties'), 'ignored');
  assert.equal(compareCopy(root, id, sample).missing, 1);
  writeFileSync(join(reviewed, 'Demo.kt'), contents);
  assert.deepEqual(compareCopy(root, id, sample), { same: 1, changed: 0, missing: 0 });
  writeFileSync(join(reviewed, 'Demo.kt'), 'changed');
  assert.equal(compareCopy(root, id, sample).changed, 1);
  assert.throws(() => compareCopy(root, id, tree('Demo.kt/nested.kt')));
});

test('真实 Git 占位仓库：无历史对象时退出 2，不创建暂存、不写工作树', t => {
  const cwd = temp(t);
  const git = (...args) => execFileSync('git', args, { cwd, env, encoding: 'utf8' });
  git('init', '-q');
  mkdirSync(join(cwd, 'app'));
  writeFileSync(join(cwd, 'app/.gitkeep'), '');
  git('add', 'app/.gitkeep');
  git('-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid', 'commit', '-qm', 'fixture');
  const before = git('status', '--porcelain');
  const result = spawnSync(process.execPath, [script], { cwd, env, encoding: 'utf8' });
  assert.equal(result.status, 2);
  const report = JSON.parse(result.stdout);
  assert.equal(report.head.app, 'placeholder');
  assert.equal(report.source.status, 'not-in-local-objects');
  assert.equal(git('status', '--porcelain'), before);
  assert.equal(git('stash', 'list'), '');
});

test('合成三父对象仅取第三父的 app 目录，缺一文件就保留差异', t => {
  const cwd = temp(t);
  const git = (...args) => execFileSync('git', ['-c', 'user.name=Fixture', '-c',
    'user.email=fixture@example.invalid', ...args], { cwd, env, encoding: 'utf8' }).trim();
  git('init', '-q');
  git('commit', '--allow-empty', '-qm', 'base');
  const first = git('rev-parse', 'HEAD');
  git('commit', '--allow-empty', '-qm', 'second');
  const second = git('rev-parse', 'HEAD');
  mkdirSync(join(cwd, 'app/src/test'), { recursive: true });
  mkdirSync(join(cwd, 'app/src/main'), { recursive: true });
  for (let i = 0; i < 121; i++) {
    writeFileSync(join(cwd, 'app/src/', i < 30 ? 'test' : 'main', i + '.kt'), contents);
  }
  for (let i = 0; i < 28; i++) writeFileSync(join(cwd, 'app', i + '.txt'), 'fixture');
  writeFileSync(join(cwd, 'outside.md'), 'outside');
  git('add', '.');
  git('commit', '-qm', 'incomplete');
  const parent = git('rev-parse', 'HEAD');
  const synthetic = third => git('commit-tree', 'HEAD^{tree}', '-p', first, '-p', second, '-p', third, '-m', 'sample');
  const incomplete = synthetic(parent);
  writeFileSync(join(cwd, 'app', 'last.txt'), 'fixture');
  git('add', 'app');
  git('commit', '-qm', 'last');
  const third = git('rev-parse', 'HEAD');
  const complete = synthetic(third);
  const report = inspectSource(cwd, complete, sample);
  assert.equal(report.source.parent, third);
  assert.equal(report.source.files, 150);
  assert.equal(report.source.status, 'counts-match');
  assert.equal(report.source.app, 'incomplete');
  assert.equal(report.headVsSource.added, 1);
  assert.equal(report.headVsSource.removed, 150);
  assert.equal(inspectSource(cwd, incomplete, sample).source.status, 'counts-differ');
});
