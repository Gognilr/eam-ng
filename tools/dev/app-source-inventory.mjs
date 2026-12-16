// WP-1.17，Q-420：只读来源清单。不会恢复、生成、构建或自动选择其他 stash。
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { lstatSync, readFileSync } from 'node:fs';
import { join } from 'node:path';

const preserved = 'a97f1a53a35d5de700431ae9447f54ab1e7fcc9a';
const markerFiles = ['gradlew', 'gradlew.bat', 'settings.gradle.kts',
  'app/build.gradle.kts', 'app/src/main/AndroidManifest.xml'];

function git(root, args) {
  const result = spawnSync('git', ['--no-replace-objects', '--no-lazy-fetch', ...args], {
    cwd: root, encoding: 'utf8', maxBuffer: 8 * 1024 * 1024, timeout: 15000,
    env: { ...process.env, GIT_OPTIONAL_LOCKS: '0', GIT_TERMINAL_PROMPT: '0' }
  });
  if (result.error || result.status !== 0) throw new Error('Git 读取失败');
  return result.stdout;
}

export function parseTree(output) {
  const tree = new Map();
  const seen = new Set();
  for (const row of output.split('\0')) {
    if (!row) continue;
    const match = /^100(?:644|755) blob ([a-f0-9]{40})\tapp\/([a-zA-Z0-9._/-]+)$/.exec(row);
    if (!match) throw new Error('仅接受普通源码文件');
    const [, sha, name] = match;
    const key = name.toLowerCase();
    if (seen.has(key) || key.split('/').some(part => !part || part.endsWith('.') ||
      /^(?:aux|prn|nul|con|com[0-9]|lpt[0-9])(?:\.|$)/.test(part) ||
      /^(?:\.git|local\.properties|\.env(?:\..*)?|.*\.(?:key|pfx|p12|jks|keystore|pem))$/.test(part))) {
      throw new Error('路径冲突或不在源码范围');
    }
    seen.add(key);
    tree.set(name, sha);
  }
  return tree;
}

export function summarize(tree) {
  const files = [...tree.keys()];
  const kotlin = files.filter(path => path.endsWith('.kt'));
  const missing = markerFiles.filter(path => !tree.has(path));
  const markers = !missing.length && kotlin.some(path => path.startsWith('app/src/main/'));
  const app = !tree.size ? 'absent' : tree.size === 1 && tree.has('.gitkeep') ? 'placeholder'
    : markers ? 'markers-present' : 'incomplete';
  return { app, files: tree.size, kotlin: kotlin.length, missing,
    tests: kotlin.filter(path => /(?:^|\/)src\/(?:test|androidTest)\//.test(path)).length };
}

export function compareTrees(source, head) {
  const result = { added: 0, removed: 0, changed: 0, same: 0 };
  for (const [name, sha] of source) {
    if (!head.has(name)) result.removed++;
    else if (head.get(name) !== sha) result.changed++;
    else result.same++;
  }
  for (const name of head.keys()) if (!source.has(name)) result.added++;
  return result;
}

// 仅查已核原树中的路径，忽略副本内额外文件，不读取 local.properties 或构建缓存。
export function compareCopy(root, id, tree) {
  if (!/^[0-9a-f]{32}$/i.test(id)) throw new Error('审核标识无效');
  const prefix = ['.tools', 'dev', 'wp117-preserved-source-review-' + id, 'source', 'app'];
  const result = { same: 0, changed: 0, missing: 0 };
  for (const [name, sha] of tree) {
    const parts = [...prefix, ...name.split('/')];
    let path = root;
    for (const [i, part] of parts.entries()) {
      path = join(path, part);
      const stat = lstatSync(path, { throwIfNoEntry: false });
      if (!stat) { result.missing++; break; }
      if (stat.isSymbolicLink()) throw new Error('不接受链接');
      if (i < parts.length - 1) {
        if (!stat.isDirectory()) throw new Error('审核目录类型不符');
        continue;
      }
      if (!stat.isFile() || stat.nlink !== 1 || stat.size > 5 * 1024 * 1024) {
        throw new Error('不是普通源码成员');
      }
      const bytes = readFileSync(path);
      const hash = createHash('sha1').update('blob ' + bytes.length + '\0').update(bytes).digest('hex');
      if (hash === sha) result.same++;
      else result.changed++;
    }
  }
  return result;
}

export function inventory(root, reviewId) {
  if (git(root, ['rev-parse', '--show-prefix']).trim()) throw new Error('请在仓库根目录执行');
  const commit = git(root, ['rev-parse', '--verify', 'HEAD^{commit}']).trim();
  const read = rev => parseTree(git(root, ['ls-tree', '-rz', rev, '--', 'app/']));
  const head = read(commit);
  const matches = git(root, ['stash', 'list', '--grep-reflog=eam-ng-pre-QA01', '--format=%H']);
  const report = { commit, head: summarize(head), qa01NameMatches: matches.split(/\s+/).filter(Boolean).length,
    ...inspectSource(root, preserved, head, reviewId) };
  if (git(root, ['rev-parse', '--verify', 'HEAD']).trim() !== commit) throw new Error('读取期间 HEAD 变化');
  return report;
}

// CLI 只使用 Q-420 固定标识；测试使用独立空仓库中的合成三父提交。
export function inspectSource(root, stash, head, reviewId) {
  if (!/^[a-f0-9]{40}$/.test(stash)) throw new Error('来源标识无效');
  const objects = git(root, ['rev-list', '--no-walk', '--ignore-missing', stash]).trim();
  if (objects !== stash) return { source: { stash, status: 'not-in-local-objects' } };
  const parent = git(root, ['rev-parse', '--verify', stash + '^3']).trim();
  const source = parseTree(git(root, ['ls-tree', '-rz', parent, '--', 'app/']));
  const stats = summarize(source);
  const matches = stats.files === 150 && stats.kotlin === 121 && stats.tests === 30;
  const report = { source: { stash, parent, ...stats, status: matches ? 'counts-match' : 'counts-differ' },
    headVsSource: compareTrees(source, head) };
  if (matches && reviewId) report.copy = compareCopy(root, reviewId, source);
  return report;
}

if (import.meta.main) {
  try {
    const args = process.argv.slice(2);
    if (args.length && (args.length !== 2 || args[0] !== '--review-id' || !/^[a-f0-9]{32}$/i.test(args[1]))) {
      throw new Error('用法错误');
    }
    const report = inventory(process.cwd(), args[1]);
    console.log(JSON.stringify(report, null, 2));
    if (report.source.status !== 'counts-match' || report.copy?.missing || report.copy?.changed) process.exitCode = 2;
  } catch {
    console.error('盘点未完成：检查项目根目录、Git 版本、本地对象及审核副本。参数仅支持 --review-id 加 32 位十六进制标识。');
    process.exitCode = 1;
  }
}
