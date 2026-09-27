// sql-concat-check：SQL 拼接检查（02 第 3.10 节；红线 3）。
// 1. MyBatis XML 和 @Select/@Insert/@Update/@Delete 注解中的 ${...}，只允许白名单中的表达式（由 SqlSafe 生成）；
// 2. Java 中把 SQL 字符串与变量用 + 拼接，或用 String.format / formatted 生成 SQL；
// 3. 使用 MyBatis-Plus 条件构造器的文件中，原生 SQL 方法（apply、last、inSql、notInSql、having）的第一个参数不是纯字符串字面量。
import { cli, err, globToRegExp, hasMarker, isMain, lineOf, mask, result } from './lib/repo.mjs';

export const name = 'sql-concat-check';

const XML_SCOPE = /^server\/src\/main\/resources\/mapper\/.+\.xml$/;
const JAVA_SCOPE = /^server\/src\/main\/java\/.+\.java$/;

const SQL_WORDS = /\b(select\s[\s\S]*\bfrom\b|insert\s+into\b|update\s+[\w.]+\s+set\b|delete\s+from\b|\bwhere\s|\border\s+by\b|\bgroup\s+by\b|\bjoin\s+[\w.]+)/i;
const STRING_LIT = String.raw`"(?:[^"\\\n]|\\.)*"`;
const CONCAT_AFTER = new RegExp(String.raw`(${STRING_LIT})\s*\+\s*(?!")`, 'g');
const CONCAT_BEFORE = new RegExp(String.raw`(?<!")\+\s*(${STRING_LIT})`, 'g');
const FORMAT = new RegExp(String.raw`(?:String\.format\(\s*(${STRING_LIT})|(${STRING_LIT})\s*\.formatted\()`, 'g');
const RAW_METHODS = /\.(apply|last|inSql|notInSql|having)\(\s*/g;
const USES_WRAPPER = /import\s+com\.baomidou\.mybatisplus\.core\.(conditions|toolkit\.Wrappers)/;
const MYBATIS_ANNOTATION = /@(Select|Insert|Update|Delete)\s*\(/g;

function whitelisted(whitelist, file, expr) {
  return whitelist.some((w) => w.expr === expr && globToRegExp(w.path ?? '**').test(file));
}

function balancedEnd(src, openIdx) {
  let depth = 0;
  for (let i = openIdx; i < src.length; i++) {
    if (src[i] === '(') depth++;
    else if (src[i] === ')' && --depth === 0) return i;
  }
  return src.length;
}

export function run(ctx) {
  const errors = [];
  const whitelist = ctx.config.sqlConcat?.whitelist ?? [];
  const files = ctx.files();

  for (const file of files.filter((f) => XML_SCOPE.test(f))) {
    const src = ctx.read(file).replace(/<!--[\s\S]*?-->/g, (m) => m.replace(/[^\n]/g, ' '));
    for (const m of src.matchAll(/\$\{\s*([^}]*?)\s*\}/g)) {
      if (!whitelisted(whitelist, file, m[1])) {
        errors.push(err(file, lineOf(src, m.index), `使用了 \${${m[1]}}；只能用 #{} 绑定参数，排序字段走 SqlSafe 白名单`));
      }
    }
  }

  for (const file of files.filter((f) => JAVA_SCOPE.test(f))) {
    const raw = ctx.read(file);
    const lines = raw.split('\n');
    const src = mask(raw, { comments: true });
    const push = (idx, msg) => {
      const line = lineOf(src, idx);
      if (!hasMarker(lines, line, 'sql-ok')) errors.push(err(file, line, msg));
    };

    for (const m of src.matchAll(MYBATIS_ANNOTATION)) {
      const open = m.index + m[0].length - 1;
      const body = src.slice(open, balancedEnd(src, open));
      for (const d of body.matchAll(/\$\{\s*([^}]*?)\s*\}/g)) {
        if (!whitelisted(whitelist, file, d[1])) push(open + d.index, `@${m[1]} 中使用了 \${${d[1]}}；只能用 #{} 绑定参数`);
      }
    }
    for (const re of [CONCAT_AFTER, CONCAT_BEFORE]) {
      for (const m of src.matchAll(re)) if (SQL_WORDS.test(m[1])) push(m.index, 'SQL 字符串与变量拼接；改用参数绑定');
    }
    for (const m of src.matchAll(FORMAT)) {
      if (SQL_WORDS.test(m[1] ?? m[2])) push(m.index, '用字符串格式化生成 SQL；改用参数绑定');
    }
    for (const m of USES_WRAPPER.test(src) ? src.matchAll(RAW_METHODS) : []) {
      const argStart = m.index + m[0].length;
      const rest = src.slice(argStart, balancedEnd(src, m.index + m[0].indexOf("(")));
      const first = rest.match(new RegExp(String.raw`^\s*${STRING_LIT}\s*(?:,|$)`));
      if (!first && /^\s*\S/.test(rest) && !/^\s*(true|false)\s*,\s*"/.test(rest)) {
        push(m.index, `.${m[1]}(...) 的 SQL 片段不是字符串字面量；原生 SQL 片段只能是常量，值用 {0} 占位绑定`);
      }
    }
  }
  return result(errors);
}

if (isMain(import.meta.url)) await cli({ name, run });
