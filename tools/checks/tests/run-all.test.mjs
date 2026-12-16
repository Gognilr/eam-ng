import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';

const entry = fileURLToPath(new URL('../run-all.mjs', import.meta.url));

for (const args of [['ac-coverge'], ['ac-coverge', 'agents-sync'], ['--self-tset', 'agents-sync']]) {
  test(`无效门禁参数应直接报错，不得输出假通过：${args.join(' ')}`, () => {
    const r = spawnSync(process.execPath, [entry, ...args], { encoding: 'utf8' });
    assert.equal(r.status, 2);
    assert.ok(r.stderr.includes(args[0]));
    assert.doesNotMatch(r.stdout, /结果：|== agents-sync/);
  });
}
