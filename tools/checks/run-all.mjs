// run-all：依次运行全部自定义检查（10-AGENTS模板第 3 节）；任何一项失败，退出码为 1。
//   node tools/checks/run-all.mjs              运行全部检查
//   node tools/checks/run-all.mjs --self-test  先运行检查脚本自身的测试（tools/checks/tests）
//   node tools/checks/run-all.mjs <名称> …     只运行指定的检查
import { spawnSync } from 'node:child_process';
import { createContext, formatIssue, REPO_ROOT } from './lib/repo.mjs';
import * as layout from './layout-check.mjs';
import * as hardcode from './hardcode-check.mjs';
import * as sqlConcat from './sql-concat-check.mjs';
import * as datascope from './datascope-check.mjs';
import * as datascopeJdbc from './datascope-jdbc.mjs';
import * as acCoverage from './ac-coverage.mjs';
import * as seed from './seed-consistency.mjs';
import * as errorCatalog from './error-catalog.mjs';
import * as agentsSync from './agents-sync.mjs';

export const CHECKS = [layout, hardcode, sqlConcat, datascope, datascopeJdbc, acCoverage, seed, errorCatalog, agentsSync];

const args = process.argv.slice(2);
const unknown = args.filter((arg) => arg !== '--self-test' && !CHECKS.some((c) => c.name === arg));
if (unknown.length) {
  console.error(`未知检查名或选项：${unknown.join('，')}。可用：--self-test、${CHECKS.map((c) => c.name).join('、')}`);
  process.exit(2);
}

let failed = 0;

if (args.includes('--self-test')) {
  const testGlob = 'tools/checks/tests/*.test.mjs';
  console.log('== 检查脚本自测');
  const r = spawnSync(process.execPath, ['--test', '--test-reporter=spec', testGlob], { stdio: 'inherit', cwd: REPO_ROOT });
  if (r.status !== 0) failed++;
}

const selected = args.filter((a) => !a.startsWith('--'));
const checks = CHECKS.filter((c) => !selected.length || selected.includes(c.name));
const ctx = createContext(REPO_ROOT);
for (const check of checks) {
  const r = await check.run(ctx, { argv: [] });
  console.log(`== ${check.name}：${r.errors.length ? `失败（${r.errors.length} 项）` : '通过'}`);
  for (const n of r.notes) console.log(`  · ${n}`);
  for (const e of r.errors) console.log(`  ✗ ${formatIssue(e)}`);
  if (r.errors.length) failed++;
}

console.log(failed ? `\n结果：${failed} 项失败` : `\n结果：${selected.length ? '所选检查通过' : '全部通过'}（${checks.length}/${CHECKS.length} 项已运行）`);
process.exitCode = failed ? 1 : 0;
