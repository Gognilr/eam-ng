// ac-coverage：验收场景静态标题索引（07 第 3 节），不判定断言或执行通过。
// 扫描模块设计文件中的 AC 编号，以及后端 @DisplayName 和 Web 测试标题：
// - 已进入开发的模块（config.json 的 acCoverage.enforcedPrefixes）中，没有测试的场景 → 失败；
// - 测试引用了文档中不存在的场景编号 → 失败；
// - 其余模块只报告标题线索。加 --report 输出定位，不代替执行收据。
import { cli, err, isMain, lineOf, mask, result } from './lib/repo.mjs';

export const name = 'ac-coverage';

const DOC_SCOPE = /^docs\/开发规划\/模块设计\/[^/]+\.md$/;
const TEST_SCOPE = /^(server\/src\/test\/.+\.java|app\/.+\/src\/test\/.+\.kt|web\/(tests|e2e)\/.+\.ts)$/;
// Markdown 和中文可紧邻编号；但编号不能嵌在 ASCII 字母、数字组成的词中。
const AC_ID = /(?<![A-Za-z0-9])AC-([A-Z]+)-(\d{3})(?![A-Za-z0-9])/g;
const DISPLAY = /@DisplayName\(\s*"(AC-[A-Z]+-\d{3})(?![A-Za-z0-9])/g;
const WEB_SCENARIO = /\b(?:describe|it|test)\s*\(\s*["'](AC-[A-Z]+-\d{3})(?![A-Za-z0-9])/g;

// Java/Kotlin source only. Preserve indices, including every CR and LF, so report locations stay stable.
export function jvmSource(source, kotlin) {
  const marks = /\/\/|\/\*|"""|"|'/g;
  const comments = [];
  const literals = [];
  let token;
  while ((token = marks.exec(source))) {
    const start = token.index;
    const opening = token[0];
    let end = marks.lastIndex;
    if (opening === '//') {
      while (end < source.length && source[end] !== '\n' && source[end] !== '\r') end++;
      comments.push([start, end]);
    } else if (opening === '/*') {
      let depth = 1;
      while (depth && end < source.length) {
        if (source.startsWith('*/', end)) {
          depth--;
          end += 2;
        } else if (kotlin && source.startsWith('/*', end)) {
          depth++;
          end += 2;
        } else {
          end++;
        }
      }
      comments.push([start, end]);
    } else {
      while (end < source.length) {
        if (source.startsWith(opening, end)) {
          end += opening.length;
          break;
        }
        // Kotlin raw strings do not process backslash escapes; Java text blocks do.
        if (source[end] === '\\' && !(kotlin && opening === '"""')) {
          end = Math.min(source.length, end + 2);
        } else {
          end++;
        }
      }
      literals.push([start, end]);
    }
    marks.lastIndex = end;
  }

  const readable = [];
  let cursor = 0;
  for (const [start, end] of comments) {
    readable.push(source.slice(cursor, start), source.slice(start, end).replace(/[^\r\n]/g, ' '));
    cursor = end;
  }
  readable.push(source.slice(cursor));
  let literal = 0;
  const text = readable.join('');
  const titles = [...text.matchAll(DISPLAY)].filter(({ index }) => {
    while (literal < literals.length && literals[literal][1] <= index) literal++;
    return literal === literals.length || index < literals[literal][0];
  });
  // 命名检查还需识别真实声明。字符串和注释保持原偏移，不能冒充包、类或测试标注。
  function code() {
    const chunks = [];
    let pos = 0;
    for (const [start, end] of literals) {
      chunks.push(text.slice(pos, start), text.slice(start, end).replace(/[^\r\n]/g, ' '));
      pos = end;
    }
    return chunks.join('') + text.slice(pos);
  }
  return { titles, code };
}

// 用等长遮罩辨别函数名是否在代码中；从原文取标题，保留行号。
// 只给出静态线索，不推断跳过状态、断言或执行结果。
function webTitles(source) {
  const code = mask(source, { strings: true });
  return [...source.matchAll(WEB_SCENARIO)].filter(({ index }) => code[index] === source[index]);
}

export function scan(ctx) {
  const defined = new Map(); // 编号 → 文档位置
  for (const f of ctx.files().filter((f) => DOC_SCOPE.test(f))) {
    const src = ctx.read(f);
    for (const m of src.matchAll(AC_ID)) if (!defined.has(m[0])) defined.set(m[0], `${f}:${lineOf(src, m.index)}`);
  }
  const tested = new Map(); // 编号 → [测试文件位置]
  for (const f of ctx.files().filter((f) => TEST_SCOPE.test(f))) {
    const src = ctx.read(f);
    const matches = f.startsWith('web/') ? webTitles(src) : jvmSource(src, f.endsWith('.kt')).titles;
    for (const m of matches) {
      const list = tested.get(m[1]) ?? [];
      list.push(`${f}:${lineOf(src, m.index)}`);
      tested.set(m[1], list);
    }
  }
  return { defined, tested };
}

export function run(ctx, { argv = [] } = {}) {
  const errors = [];
  const notes = [];
  const enforced = new Set(ctx.config.acCoverage?.enforcedPrefixes ?? []);
  const { defined, tested } = scan(ctx);

  const byPrefix = new Map();
  for (const id of defined.keys()) {
    const prefix = id.split('-')[1];
    const s = byPrefix.get(prefix) ?? { total: 0, covered: 0 };
    s.total++;
    if (tested.has(id)) s.covered++;
    byPrefix.set(prefix, s);
    if (enforced.has(prefix) && !tested.has(id)) {
      const [file, line] = defined.get(id).split(/:(\d+)$/);
      errors.push(err(file, Number(line), `${id} 没有对应的测试（@DisplayName("${id} …")）`));
    }
  }
  for (const [id, where] of tested) {
    if (!defined.has(id)) {
      const [file, line] = where[0].split(/:(\d+)$/);
      errors.push(err(file, Number(line), `测试引用的 ${id} 不在任何模块设计文件中`));
    }
  }
  for (const p of enforced) if (!byPrefix.has(p)) errors.push(err('tools/checks/config.json', 0, `强制覆盖的前缀 ${p} 在模块设计文件中没有任何场景`));

  const summary = [...byPrefix.entries()]
    .sort(([a], [b]) => a.localeCompare(b))
    .map(([p, s]) => `${p} ${s.covered}/${s.total}${enforced.has(p) ? '（强制）' : ''}`)
    .join('，');
  notes.push(`场景 ${defined.size} 个，有静态标题线索 ${[...defined.keys()].filter((id) => tested.has(id)).length} 个：${summary || '无'}；断言和运行结果未核实`);
  if (argv.includes('--report')) {
    for (const id of [...defined.keys()].sort()) notes.push(`${id}  ${tested.get(id)?.join('，') ?? '（无匹配标题）'}`);
  }
  return result(errors, notes);
}

if (isMain(import.meta.url)) await cli({ name, run });
