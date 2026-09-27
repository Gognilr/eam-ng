// hardcode-check：写死检查（02 第 7 节；红线 1）。
// 1. 业务代码中出现组织名称、人名、角色名称（名称列表取自默认配置包和测试工厂数据）；
// 2. 比较运算中直接使用数字字面量（0、1、-1 除外；技术性常量用 “// hardcode-ok: 原因” 豁免）；
// 3. 后端直接取系统时间：LocalDateTime.now() 等无参 now()、new Date()。
import { cli, err, hasMarker, isMain, lineOf, mask, result } from './lib/repo.mjs';

export const name = 'hardcode-check';

const CODE_SCOPES = [
  /^server\/src\/main\/java\/.+\.java$/,
  /^web\/src\/(?!api\/generated\/).+\.(ts|vue)$/,
  /^app\/.+\/src\/main\/.+\.kt$/,
];

// 名称来源：默认配置包中的组织、角色部分；测试工厂数据（虚构的组织和人员）
const NAME_SOURCES = [
  /^server\/src\/main\/resources\/db\/seed\/default\/(org|authz)\/.+\.json$/,
  /^server\/src\/test\/resources\/fixtures\/plant\/.+\.json$/,
];

const ALLOWED_NUMBERS = new Set(['0', '1', '-1', '0.0', '1.0']);
const NUM = String.raw`-?\d+(?:\.\d+)?`;
const CMP = String.raw`(?:<=|>=|===|!==|==|!=|(?<![-=<>])<(?![<=])|(?<![-=<>])>(?![>=]))`;
const CMP_RIGHT = new RegExp(String.raw`${CMP}\s*(${NUM})[LlDdFf]?(?![\w.])`, 'g');
const CMP_LEFT = new RegExp(String.raw`(?<![\w.])(${NUM})[LlDdFf]?\s*${CMP}`, 'g');
const BIGDECIMAL_CMP = /compareTo\(\s*(?:new\s+BigDecimal\(\s*"?|BigDecimal\.valueOf\(\s*)(-?\d+(?:\.\d+)?)/g;
const SYSTEM_TIME = /\b(?:(LocalDateTime|OffsetDateTime|ZonedDateTime|LocalDate|LocalTime|Instant|YearMonth|Year)\.now\(\s*\)|new\s+(?:java\.util\.)?Date\(\s*\))/g;

export function collectNames(ctx) {
  const names = new Set();
  const visit = (v) => {
    if (Array.isArray(v)) v.forEach(visit);
    else if (v && typeof v === 'object') {
      for (const [k, val] of Object.entries(v)) {
        if (typeof val === 'string' && /(^|[a-z])(name|Name)$/.test(k) && /[一-鿿]{2,}/.test(val)) names.add(val.trim());
        else visit(val);
      }
    }
  };
  for (const f of ctx.files().filter((f) => NAME_SOURCES.some((re) => re.test(f)))) {
    try {
      visit(JSON.parse(ctx.read(f)));
    } catch {
      // JSON 格式错误由 seed-consistency 报告
    }
  }
  return [...names].sort((a, b) => b.length - a.length);
}

function scriptPart(file, src) {
  if (!file.endsWith('.vue')) return src;
  // 只检查 <script> 块中的比较运算，模板保持原位置但清空
  return src.replace(/(<template[\s\S]*?<\/template>)|(<style[\s\S]*?<\/style>)/g, (m) => m.replace(/[^\n]/g, ' '));
}

export function run(ctx) {
  const errors = [];
  const names = collectNames(ctx);
  const files = ctx.files().filter((f) => CODE_SCOPES.some((re) => re.test(f)));

  for (const file of files) {
    const src = ctx.read(file);
    const lines = src.split('\n');
    const noComments = mask(src, { comments: true });

    for (const n of names) {
      let idx = noComments.indexOf(n);
      while (idx !== -1) {
        const line = lineOf(noComments, idx);
        if (!hasMarker(lines, line, 'hardcode-ok')) errors.push(err(file, line, `出现组织、人员或角色名称“${n}”，应来自配置`));
        idx = noComments.indexOf(n, idx + n.length);
      }
    }

    const code = scriptPart(file, mask(src, { comments: true, strings: true }));
    for (const re of [CMP_RIGHT, CMP_LEFT]) {
      re.lastIndex = 0;
      for (const m of code.matchAll(re)) {
        if (ALLOWED_NUMBERS.has(m[1])) continue;
        const line = lineOf(code, m.index);
        if (!hasMarker(lines, line, 'hardcode-ok')) {
          errors.push(err(file, line, `比较运算中直接使用数字 ${m[1]}；阈值、天数、时限应来自配置（技术常量加 “// hardcode-ok: 原因”）`));
        }
      }
    }
    for (const m of noComments.matchAll(BIGDECIMAL_CMP)) {
      if (ALLOWED_NUMBERS.has(m[1])) continue;
      const line = lineOf(noComments, m.index);
      if (!hasMarker(lines, line, 'hardcode-ok')) errors.push(err(file, line, `金额比较中直接使用数字 ${m[1]}，应来自配置`));
    }

    if (file.startsWith('server/')) {
      for (const m of code.matchAll(SYSTEM_TIME)) {
        errors.push(err(file, lineOf(code, m.index), `直接取系统时间“${m[0]}”；应注入 Clock（02 第 3.7 节）`));
      }
    }
  }
  const dedup = new Map(errors.map((e) => [`${e.file}:${e.line}:${e.message}`, e]));
  return result([...dedup.values()], [`已检查 ${files.length} 个代码文件；名称列表 ${names.length} 项`]);
}

if (isMain(import.meta.url)) await cli({ name, run });
