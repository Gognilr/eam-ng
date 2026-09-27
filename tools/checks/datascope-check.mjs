// datascope-check：数据范围注解检查（02 第 3.10 节；红线 4）。
// 1. Mapper 接口中的查询方法必须标注 @DataScope(docType = "…") 或 @NoDataScope(reason = "…")；
// 2. app、web 层不直接调用 MyBatis-Plus 内置的列表查询（selectList、selectPage 等），
//    因为内置方法上无法标注数据范围；确有必要的加 “// datascope-ok: 原因”。
import { cli, err, hasMarker, isMain, lineOf, mask, result } from './lib/repo.mjs';

export const name = 'datascope-check';

const JAVA_SCOPE = /^server\/src\/main\/java\/.+\.java$/;
const QUERY_METHOD = /^(select|find|search|list|page|get|count|query|load|exists|stat|sum|export)[A-Z_]?/;
const BUILTIN_QUERY = /\b\w*[Mm]apper\s*\.\s*(selectList|selectPage|selectMaps|selectMapsPage|selectObjs|selectCount|selectOne|exists)\s*\(/g;

function isMapper(src) {
  return /@Mapper\b/.test(src) || /interface\s+\w+\s+extends\s+[\w.]*BaseMapper\s*</.test(src);
}

/** 去掉注解（含带括号的参数），保留等长空白。 */
function stripAnnotations(seg) {
  let out = '';
  let i = 0;
  while (i < seg.length) {
    const m = seg.slice(i).match(/^@[\w.]+\s*/);
    if (m && (i === 0 || !/\w/.test(seg[i - 1]))) {
      let j = i + m[0].length;
      if (seg[j] === '(') {
        let depth = 0;
        for (; j < seg.length; j++) {
          if (seg[j] === '(') depth++;
          else if (seg[j] === ')' && --depth === 0) {
            j++;
            break;
          }
        }
      }
      out += ' '.repeat(j - i);
      i = j;
    } else out += seg[i++];
  }
  return out;
}

/** 找出接口体第一层的抽象方法声明，返回 { name, annotations, index }。 */
export function interfaceMethods(src) {
  const decl = src.match(/\binterface\s+\w+[^{]*\{/);
  if (!decl) return [];
  const methods = [];
  let depth = 0;
  let segStart = decl.index + decl[0].length;
  for (let i = segStart; i < src.length; i++) {
    const c = src[i];
    if (c === '{') depth++;
    else if (c === '}') {
      if (depth === 0) break;
      if (--depth === 0) segStart = i + 1; // 跳过 default 方法、内部类型
    } else if (c === ';' && depth === 0) {
      const seg = src.slice(segStart, i);
      const bare = stripAnnotations(seg);
      const m = bare.match(/([A-Za-z_]\w*)\s*\(/);
      if (m && !/\b(static|default)\b/.test(bare.slice(0, m.index))) {
        methods.push({ name: m[1], annotations: seg.slice(0, m.index), index: segStart + m.index });
      }
      segStart = i + 1;
    }
  }
  return methods;
}

export function run(ctx) {
  const errors = [];
  let mapperCount = 0;
  for (const file of ctx.files().filter((f) => JAVA_SCOPE.test(f))) {
    const raw = ctx.read(file);
    const lines = raw.split('\n');
    const src = mask(raw, { comments: true });

    if (isMapper(src)) {
      mapperCount++;
      for (const m of interfaceMethods(src)) {
        if (!QUERY_METHOD.test(m.name)) continue;
        const line = lineOf(src, m.index);
        const ds = m.annotations.match(/@DataScope\s*\(([^)]*)\)/);
        const nds = m.annotations.match(/@NoDataScope\s*\(([^)]*)\)/);
        if (ds) {
          const docType = ds[1].match(/docType\s*=\s*"([^"]*)"/);
          if (!docType || !/^[A-Z][A-Z0-9_]*$/.test(docType[1])) {
            errors.push(err(file, line, `${m.name}：@DataScope 缺少合法的 docType（大写单据类型编码）`));
          }
        } else if (nds) {
          const reason = nds[1].match(/reason\s*=\s*"([^"]*)"/);
          if (!reason || !reason[1].trim()) errors.push(err(file, line, `${m.name}：@NoDataScope 必须写明 reason`));
        } else {
          errors.push(err(file, line, `${m.name}：查询方法缺少 @DataScope(docType = "…") 或 @NoDataScope(reason = "…")`));
        }
      }
    }

    if (/\/(app|web)\//.test(file)) {
      for (const m of src.matchAll(BUILTIN_QUERY)) {
        const line = lineOf(src, m.index);
        if (!hasMarker(lines, line, 'datascope-ok')) {
          errors.push(err(file, line, `直接调用内置查询 ${m[1]}(...)，绕过数据范围；改为 Mapper 中带 @DataScope 的方法`));
        }
      }
    }
  }
  return result(errors, [`已检查 ${mapperCount} 个 Mapper`]);
}

if (isMain(import.meta.url)) await cli({ name, run });
