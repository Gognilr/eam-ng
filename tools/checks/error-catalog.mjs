// error-catalog：错误码目录（02 第 3.5 节）。
// 扫描全部实现 ErrorCode 的枚举：编号唯一、前缀与模块一致、格式为 前缀-三位数字；保留 Q-142 登记的 P3 文件离线错误码例外。
// 生成 docs/开发规划/生成/错误码目录.md。默认只比对（目录过期即失败），加 --write 重新生成。
import { cli, err, isMain, lineOf, mask, moduleOf, result } from './lib/repo.mjs';

export const name = 'error-catalog';

export const CATALOG = 'docs/开发规划/生成/错误码目录.md';
const JAVA_SCOPE = /^server\/src\/main\/java\/.+\.java$/;

// 02 第 3.5 节：平台模块的前缀；业务模块为大写模块编码
export const PLATFORM_PREFIX = {
  iam: 'IAM', org: 'ORG', authz: 'AUTHZ', rule: 'RULE', lifecycle: 'LC', approval: 'APV', config: 'CFG',
  attr: 'ATTR', file: 'FILE', imports: 'IMP', print: 'PRT', search: 'SEARCH', notify: 'NTF', audit: 'AUD',
  feature: 'FEAT', integration: 'ITG', schedule: 'SCH', sync: 'SYNC', ops: 'OPS', common: 'COMMON',
};

export function prefixOf(module) {
  return PLATFORM_PREFIX[module] ?? module.toUpperCase();
}

const ENUM_DECL = /\benum\s+(\w+)\s+implements\s+[^{]*\bErrorCode\b[^{]*\{/g;
const ENTRY = /(?:^|[\s,{])([A-Z][A-Z0-9_]*)\s*\(\s*"([^"]*)"\s*,\s*"((?:[^"\\]|\\.)*)"/g;
const REGISTERED_EXCEPTION = new Set(['file:FILE-ARCHIVED-OFFLINE']);

export function collect(ctx) {
  const entries = [];
  const errors = [];
  for (const file of ctx.files().filter((f) => JAVA_SCOPE.test(f))) {
    const raw = ctx.read(file);
    const src = mask(raw, { comments: true });
    const code = mask(raw, { comments: true, strings: true });
    for (const decl of src.matchAll(ENUM_DECL)) {
      const bodyStart = decl.index + decl[0].length;
      const constantsEnd = code.indexOf(';', bodyStart);
      const body = src.slice(bodyStart, constantsEnd < 0 ? src.length : constantsEnd);
      const module = moduleOf(file);
      if (module !== 'common' && !/\/domain\/[^/]+\.java$/.test(file)) {
        errors.push(err(file, lineOf(src, decl.index), `错误码枚举 ${decl[1]} 应放在模块的 domain 包中`));
      }
      for (const m of body.matchAll(ENTRY)) {
        entries.push({ code: m[2], constant: m[1], message: m[3], enumName: decl[1], module, file, line: lineOf(src, bodyStart + m.index) });
      }
    }
  }
  return { entries, errors };
}

export function render(entries) {
  const rows = [...entries]
    .sort((a, b) => a.code.localeCompare(b.code))
    .map((e) => `| ${e.code} | ${e.module} | ${e.enumName}.${e.constant} | ${e.message.replace(/\|/g, '\\|')} |`);
  return [
    '# 错误码目录',
    '',
    '> 由 `tools/checks/error-catalog.mjs --write` 从代码生成，**不要手改**（02-架构与工程规范第 3.5 节）。',
    '> 已发布的错误码不能改变含义、不能复用。',
    '',
    '| 错误码 | 模块 | 枚举常量 | 消息 |',
    '|---|---|---|---|',
    ...(rows.length ? rows : ['| — | — | — | 尚无错误码 |']),
    '',
  ].join('\n');
}

export function run(ctx, { argv = [] } = {}) {
  const { entries, errors } = collect(ctx);
  const seen = new Map();
  for (const e of entries) {
    const prefix = prefixOf(e.module ?? '');
    const format = e.module === 'common' ? /^COMMON-[0-9A-Z]+(-[0-9A-Z]+)*$/ : new RegExp(`^${prefix}-\\d{3}$`);
    if (!format.test(e.code) && !REGISTERED_EXCEPTION.has(`${e.module}:${e.code}`)) {
      errors.push(err(e.file, e.line, `错误码 ${e.code} 不符合格式 ${e.module === 'common' ? 'COMMON-…' : `${prefix}-三位数字`}（模块 ${e.module}）`));
    }
    if (seen.has(e.code)) errors.push(err(e.file, e.line, `错误码 ${e.code} 重复（另见 ${seen.get(e.code)}）`));
    else seen.set(e.code, `${e.file}:${e.line}`);
  }

  const expected = render(entries);
  const current = ctx.exists(CATALOG) ? ctx.read(CATALOG).replace(/\r\n/g, '\n') : null;
  const notes = [`错误码 ${entries.length} 个`];
  if (argv.includes('--write')) {
    if (!errors.length) {
      ctx.write(CATALOG, expected);
      notes.push(`已生成 ${CATALOG}`);
    }
  } else if (current !== expected) {
    errors.push(err(CATALOG, 0, '错误码目录与代码不一致；运行 node tools/checks/error-catalog.mjs --write 重新生成'));
  }
  return result(errors, notes);
}

if (isMain(import.meta.url)) await cli({ name, run });
