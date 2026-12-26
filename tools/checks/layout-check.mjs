// layout-check：目录与命名规范（14-目录与命名规范第 13 节）。
import path from 'node:path';
import { cli, err, isMain, matchesAny, result } from './lib/repo.mjs';

import { jvmSource } from './ac-coverage.mjs';

export const name = 'layout-check';

const MAX_SIZE = 5 * 1024 * 1024;

// 14 第 2 节：顶层只允许以下各项
export const TOP_LEVEL = new Set([
  '.editorconfig',
  '.gitattributes',
  '.gitignore',
  'AGENTS.md',
  'CLAUDE.md',
  'README.md',
  'VERSIONS.md',
  '.github',
  'docs',
  'server',
  'web',
  'app',
  'deploy',
  'tools',
]);

// docs/ 下按目录规定文件名（14 第 1、11 节）；未列出的 docs 子目录一律不允许
const DOC_RULES = [
  [/^docs\/开发规划\/生成\/[^/]+$/, /^([^/]+\.md|\.gitkeep)$/, '生成文档为 .md'],
  [/^docs\/开发规划\/模块设计\/[^/]+$/, /^(\d{2}|P\d|B\d{2})-[^/]+\.md$/, '模块设计文件为 NN-、P<n>-、B<nn>- 开头的 .md'],
  [/^docs\/开发规划\/[^/]+$/, /^(\d{2}-[^/]+\.md|README\.md)$/, '开发规划文档为 NN-名称.md'],
  [/^docs\/新系统规划\/[^/]+$/, /^[^/]+-v\d+\.(md|docx)$/, '业务规格为 名称-v版本.md'],
  [/^docs\/技术验证\/[^/]+$/, /^(spike-\d{2}-[^/]+\.md|\.gitkeep)$/, 'spike 报告为 spike-NN-主题.md'],
  [/^docs\/运维手册\/[^/]+$/, /^(\d{2}-[^/]+\.md|README\.md|\.gitkeep)$/, '运维手册为 NN-主题.md 或 README.md 索引'],
  [/^docs\/发布说明\/[^/]+$/, /^(v\d+\.\d+\.\d+\.md|\.gitkeep)$/, '发布说明为 v主.次.补丁.md'],
];

const SAFE_SEGMENT = /^[A-Za-z0-9._-]+$/;
const KEBAB = /^[a-z0-9]+(-[a-z0-9]+)*(\.[a-z0-9]+)*$/;

// 14 第 12 节：密钥、证书、本机配置、运行数据
const FORBIDDEN = [
  /\.(key|pem|pfx|p12|jks|keystore)$/i,
  /(^|\/)master\.key$/,
  /\.local\.(yml|json)$/,
  /(^|\/)\.env(\..+)?$/,
  /(^|\/)local\.properties$/,
  /(^|\/)\.idea\//,
  /(^|\/)\.vscode\/(?!extensions\.json$)/,
  /\.(log|db|db-journal)$/,
];

// 07 §3、14 §7：仅认可真实测试源集中的同名、同号场景类。
function kotlinScenario(ctx, file, base) {
  const location = file.match(/^app\/(?:[A-Za-z0-9-]+\/)+src\/(?:test|testDebug|androidTest)\/(?:java|kotlin)\/(com\/plant\/eam\/app\/(?:\w+\/)*scenario)\/[^/]+\.kt$/);
  const id = base.match(/^AC_([A-Z]+)_(\d{3})_[A-Z][A-Za-z0-9]*Test\.kt$/);
  if (!location || !id) return false;
  const { titles, code } = jvmSource(ctx.read(file), true);
  const source = code();
  if (source.match(/^\s*package\s+([\w.]+)/m)?.[1] !== location[1].replaceAll('/', '.')) return false;
  const title = titles[0];
  if (!title || title[1] !== 'AC-' + id[1] + '-' + id[2]) return false;
  const declaration = source.slice(title.index).match(/^@DisplayName\(\s*\)\s*class\s+(\w+)\b/);
  return declaration?.[1] === base.slice(0, -3) && /@Test\b/.test(source.slice(title.index + declaration[0].length));
}

function checkName(file, ctx) {
  const base = path.posix.basename(file);
  const ext = path.posix.extname(base);

  if (file.startsWith('docs/')) {
    for (const [dirRe, nameRe, hint] of DOC_RULES) {
      if (dirRe.test(file)) return nameRe.test(base) ? null : `文件名不符合规范：${hint}`;
    }
    return 'docs/ 下只允许 新系统规划、开发规划（含 模块设计、生成）、技术验证、运维手册、发布说明';
  }

  const bad = file.split('/').find((seg) => !SAFE_SEGMENT.test(seg));
  if (bad) return `路径“${bad}”含有 a-z A-Z 0-9 - _ . 以外的字符`;

  const mig = file.match(/^server\/src\/main\/resources\/db\/migration\/([^/]+)\/([^/]+)$/);
  if (mig) {
    const [, mod, fname] = mig;
    if (fname === '.gitkeep') return null;
    const m = fname.match(/^(?:V\d{12}__|R__)([a-z0-9]+)_[a-z0-9_]+\.sql$/);
    if (!m) return '迁移脚本应为 V<yyyyMMddHHmm>__<模块>_<说明>.sql 或 R__<模块>_<说明>.sql';
    if (m[1] !== mod) return `迁移脚本的模块编码“${m[1]}”与目录“${mod}”不一致`;
    return null;
  }
  if (/^server\/src\/main\/resources\/db\/migration\/[^/]+$/.test(file) && base !== '.gitkeep') {
    return '迁移脚本必须放在 db/migration/<模块编码>/ 下';
  }

  if (ext === '.java' && !/^([A-Z][A-Za-z0-9_]*|package-info|module-info)\.java$/.test(base)) {
    return 'Java 文件名应为类名（PascalCase）';
  }
  if (ext === '.kt' && !/^[A-Z][A-Za-z0-9]*\.kt$/.test(base)) {
    if (!kotlinScenario(ctx, file, base)) return 'Kotlin 文件名应为类名（PascalCase），验收场景须同包、同名、同号且含测试';
  }
  if (ext === '.vue' && !/^[A-Z][A-Za-z0-9]*\.vue$/.test(base)) return 'Vue 组件文件名应为 PascalCase';
  if (/^web\/src\//.test(file) && !/^web\/src\/api\/generated\//.test(file) && ['.ts', '.css'].includes(ext)) {
    if (!KEBAB.test(base)) return '前端的非组件文件名应为小写短横线（kebab-case）';
  }
  if (/^tools\//.test(file) && ['.mjs', '.ps1', '.cmd', '.json', '.toml'].includes(ext) && !KEBAB.test(base)) {
    return 'tools/ 下的脚本文件名应为小写短横线（kebab-case）';
  }
  if (/^app\/.+\/src\/main\/res\/[^/]+\/[^/]+$/.test(file) && !/^[a-z0-9_]+\.[a-z0-9]+$/.test(base)) {
    return 'Android 资源文件名应为小写下划线';
  }
  return null;
}

function checkScenario(ctx, file) {
  const base = path.posix.basename(file, '.java');
  const src = ctx.read(file);
  const display = src.match(/@DisplayName\(\s*"(AC-[A-Z]+-\d{3})/);
  const inScenario = /^server\/src\/test\/java\/.+\/scenario\/[^/]+\.java$/.test(file);
  const byName = base.match(/^AC_([A-Z]+)_(\d{3})_[A-Za-z0-9]+Test$/);
  if (!inScenario && !display) return null;
  if (inScenario && !byName) return '验收场景测试类名应为 AC_<模块>_<序号>_<英文简述>Test';
  if (!inScenario && display) return '带 AC 编号的测试应放在 scenario 包中';
  if (!display) return '验收场景测试缺少 @DisplayName("AC-…")';
  const expected = `AC-${byName[1]}-${byName[2]}`;
  return display[1] === expected ? null : `类名对应 ${expected}，但 @DisplayName 为 ${display[1]}`;
}

export function run(ctx) {
  const errors = [];
  const files = ctx.files();
  const bigWhitelist = ctx.config.layout?.bigFileWhitelist ?? [];

  for (const file of files) {
    const top = file.split('/')[0];
    if (!TOP_LEVEL.has(top)) errors.push(err(file, 0, `不允许的顶层目录或文件“${top}”（14 第 2 节）`));
    if (FORBIDDEN.some((re) => re.test(file))) errors.push(err(file, 0, '禁止入库的文件（密钥、证书、本机配置或运行数据，14 第 12 节）'));
    const nameProblem = checkName(file, ctx);
    if (nameProblem) errors.push(err(file, 0, nameProblem));
    if (file.endsWith('.java') && file.startsWith('server/src/test/')) {
      const p = checkScenario(ctx, file);
      if (p) errors.push(err(file, 0, p));
    }
    if (ctx.size(file) > MAX_SIZE && !matchesAny(file, bigWhitelist)) {
      errors.push(err(file, 0, '文件超过 5 MB，且不在白名单中（tools/checks/config.json）'));
    }
  }

  if (ctx.exists('AGENTS.md') !== ctx.exists('CLAUDE.md') ||
      (ctx.exists('AGENTS.md') && ctx.read('AGENTS.md') !== ctx.read('CLAUDE.md'))) {
    errors.push(err('CLAUDE.md', 0, 'AGENTS.md 与 CLAUDE.md 内容不同'));
  }
  return result(errors, [`已检查 ${files.length} 个文件`]);
}

if (isMain(import.meta.url)) await cli({ name, run });
